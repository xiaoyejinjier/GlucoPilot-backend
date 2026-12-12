package com.threadfit.glucopilot.ai.business.kb.eval.service.impl;

import com.threadfit.glucopilot.ai.business.kb.eval.service.KbEvalAnswerer;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.client.AiChatClientRegistry;
import com.threadfit.glucopilot.ai.prompt.service.AiPromptTemplateService;
import com.threadfit.glucopilot.ai.routing.SceneModelResolver;
import com.threadfit.glucopilot.ai.scene.SceneCode;
import com.threadfit.glucopilot.ai.support.AiCallContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.stereotype.Service;

import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.List;

/**
 * 用大模型作答的评测实现。
 *
 * <h2>为什么用 utility client</h2>
 * 评测必须干净：不挂对话侧的 Advisor、不注入长期记忆、不带 16 个工具，也不该被对话侧的医疗关键词
 * 硬拦截改写（那会把「检索/提示词的问题」记成「安全拦截的问题」）。{@code utilityClient()} 正合适，
 * 同时它仍走 {@link AiChatClientRegistry}，模型热切换与凭据解析只有一份知识。
 *
 * <h2>为什么用 {@code messages(...)} 而不是 {@code user(...)}</h2>
 * 后者会把入参当模板渲染，证据正文里一旦出现花括号就会被 ST 当变量表达式抛错（V22/V27 的老坑）。
 *
 * <h2>失败语义</h2>
 * 任何环节失败都返回空答案而不是抛异常：单例失败不能被吞，但也不能让一整批评测崩掉——
 * 空答案会在判定阶段自然地得到 {@code REFUSED_WRONG}，并作为「这道题没答出来」计入统计。
 */
@Service
public class KbEvalAnswererImpl implements KbEvalAnswerer {

    private static final Logger LOG = LoggerFactory.getLogger(KbEvalAnswererImpl.class);

    /** 800 token 输出上限 + 中文标点，45 秒与审核同档；再长对评测没有意义。 */
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(45);

    /** 评测只注入 top-k（上限 5），这里再夹一次，防止调用方传错。 */
    private static final int MAX_PASSAGES = 5;

    /** 产出上限：提示词要求 300 字以内，这里留 4 倍余量用于兜住模型跑飞，落库列是 text。 */
    private static final int MAX_ANSWER_CHARS = 1200;

    private final AiChatClientRegistry clients;

    private final AiPromptTemplateService prompts;

    private final SceneModelResolver sceneModelResolver;

    public KbEvalAnswererImpl(AiChatClientRegistry clients,
                              AiPromptTemplateService prompts,
                              SceneModelResolver sceneModelResolver) {
        this.clients = clients;
        this.prompts = prompts;
        this.sceneModelResolver = sceneModelResolver;
    }

    @Override
    public Answer answer(String question, List<KbPassage> passages) {
        if (question == null || question.isBlank()) {
            return new Answer("", "");
        }
        String system;
        try {
            system = prompts.systemPrompt(SceneCode.KB_EVAL_ANSWER);
        } catch (RuntimeException ex) {
            LOG.warn("读取知识库评测作答提示词失败，本题记空答案", ex);
            return new Answer("", "");
        }
        String payload = payload(question, passages);
        try {
            Answer result =
                    Mono.fromCallable(() -> call(system, payload))
                            .subscribeOn(Schedulers.boundedElastic())
                            .timeout(CALL_TIMEOUT)
                            .block();
            return result == null ? new Answer("", "") : result;
        } catch (RuntimeException ex) {
            LOG.warn("知识库评测作答调用失败 question={}", brief(question), ex);
            return new Answer("", "");
        }
    }

    /**
     * 拼给模型的用户消息：问题 + 编号证据。
     *
     * <p>证据用「（1）」而不是「[1]」：方括号在部分模板里同样有语义，且中文括号更贴近提示词里的表述。
     * 没有证据时显式写「（无）」，让「明确说没收录」有可依据的输入，而不是让它面对一片空白去猜。</p>
     *
     * @param question 问题原文
     * @param passages 检索片段
     * @return 用户消息正文
     */
    static String payload(String question, List<KbPassage> passages) {
        StringBuilder sb = new StringBuilder();
        sb.append("问题：\n").append(question.trim()).append("\n\n证据：\n");
        if (passages == null || passages.isEmpty()) {
            sb.append("（无）");
            return sb.toString();
        }
        int index = 1;
        for (KbPassage passage : passages) {
            if (passage == null) {
                continue;
            }
            if (index > MAX_PASSAGES) {
                break;
            }
            sb.append("（").append(index).append("）").append(safe(passage.citation())).append("\n");
            sb.append(safe(passage.text())).append("\n");
            index++;
        }
        return sb.toString();
    }

    /**
     * 发起一次作答调用。
     *
     * @param system  系统提示词
     * @param payload 用户消息
     * @return 答案产物
     */
    private Answer call(String system, String payload) {
        ChatClient client = clients.utilityClient();
        ChatOptions.Builder<?> options =
                sceneModelResolver.hasOverrides(SceneCode.KB_EVAL_ANSWER)
                        ? sceneModelResolver.optionsFor(SceneCode.KB_EVAL_ANSWER)
                        : null;
        var spec = client.prompt().messages(new SystemMessage(system), new UserMessage(payload));
        if (options != null) {
            spec = spec.options(options);
        }
        var request = spec;
        var response = AiCallContext.run(
                new AiCallContext.Call(SceneCode.KB_EVAL_ANSWER, null, null),
                () -> request.call().chatResponse());
        if (response == null
                || response.getResult() == null
                || response.getResult().getOutput() == null) {
            return new Answer("", "");
        }
        String text = response.getResult().getOutput().getText();
        if (text == null) {
            text = "";
        }
        String modelCode = response.getMetadata() == null || response.getMetadata().getModel() == null
                ? ""
                : response.getMetadata().getModel();
        return new Answer(trim(text), modelCode);
    }

    /**
     * 去首尾空白并按字符数截断。
     *
     * @param text 模型输出
     * @return 处理后的答案
     */
    private static String trim(String text) {
        String value = text.strip();
        if (value.length() <= MAX_ANSWER_CHARS) {
            return value;
        }
        return value.substring(0, MAX_ANSWER_CHARS);
    }

    private static String safe(String value) {
        return value == null ? "" : value.strip();
    }

    private static String brief(String question) {
        String value = question.strip();
        return value.length() <= 30 ? value : value.substring(0, 30);
    }
}
