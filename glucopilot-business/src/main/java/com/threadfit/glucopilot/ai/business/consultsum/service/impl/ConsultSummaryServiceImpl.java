package com.threadfit.glucopilot.ai.business.consultsum.service.impl;

import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryInput;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryOutcome;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryResult;
import com.threadfit.glucopilot.ai.business.consultsum.service.ConsultSummaryService;
import com.threadfit.glucopilot.ai.business.consultsum.support.ConsultSummaryException;
import com.threadfit.glucopilot.ai.business.consultsum.support.ConsultSummaryParser;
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

/**
 * 用大模型生成问诊结果摘要的实现。
 *
 * <h2>为什么用 utility client 而不是对话 client</h2>
 * 摘要请求必须干净：不能带上对话场景的系统提示词、长期记忆注入、工具调用，也不能被对话侧的
 * 医疗关键词硬拦截改写。{@code utilityClient()} 是不挂 Advisor、不挂工具的裸客户端，正好满足；
 * 同时它仍走 {@link AiChatClientRegistry}，模型热切换与凭据解析只有一份知识。
 *
 * <h2>超时为什么取 60 秒而不是审核的 45 秒</h2>
 * 摘要的场景配置给到了 900 token 的输出上限（8 个字段 + 300 字正文），比审核的 300 token 大，
 * 生成时间也更长；60 秒留足中文标点与 JSON 转义的余量，又不会让医生提交后等太久。
 *
 * <h2>失败语义</h2>
 * 报告为空 → {@link ConsultSummaryException}(permanent=true)，落 FAILED 不再重试；
 * 其余（读提示词、调模型、解析输出）→ permanent=false，由 MQ 死信重投再试。
 */
@Service
public class ConsultSummaryServiceImpl implements ConsultSummaryService {

    private static final Logger LOG = LoggerFactory.getLogger(ConsultSummaryServiceImpl.class);

    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(60);

    private final AiChatClientRegistry clients;

    private final AiPromptTemplateService prompts;

    private final SceneModelResolver sceneModelResolver;

    public ConsultSummaryServiceImpl(
            AiChatClientRegistry clients,
            AiPromptTemplateService prompts,
            SceneModelResolver sceneModelResolver) {
        this.clients = clients;
        this.prompts = prompts;
        this.sceneModelResolver = sceneModelResolver;
    }

    @Override
    public ConsultSummaryOutcome generate(ConsultSummaryInput input) {
        if (input == null || input.reportText() == null || input.reportText().isBlank()) {
            throw new ConsultSummaryException("医生报告为空，无法生成摘要", true);
        }
        String promptVersion = promptVersion();
        String system;
        try {
            system = prompts.systemPrompt(SceneCode.CONSULT_SUMMARY);
        } catch (RuntimeException ex) {
            LOG.warn("读取问诊总结提示词失败，按可重试失败处理", ex);
            throw new ConsultSummaryException("提示词暂不可用，请稍后重试", false);
        }
        Answer answer;
        try {
            answer =
                    Mono.fromCallable(() -> call(system, input))
                            .subscribeOn(Schedulers.boundedElastic())
                            .timeout(CALL_TIMEOUT)
                            .block();
        } catch (RuntimeException ex) {
            LOG.warn("问诊总结模型调用未完成 consultationId={}", input.consultationId(), ex);
            throw new ConsultSummaryException("摘要生成超时或服务暂不可用，请稍后重试", false);
        }
        String text = answer == null ? null : answer.text();
        ConsultSummaryResult result = ConsultSummaryParser.parse(text);
        return new ConsultSummaryOutcome(result, answer == null ? "" : answer.modelCode(), promptVersion);
    }

    /** 读当前生效提示词的版本标签；读不到时给空串（不阻断生成，但落库后少一个溯源）。 */
    private String promptVersion() {
        try {
            return prompts.versionTag(SceneCode.CONSULT_SUMMARY);
        } catch (RuntimeException ex) {
            LOG.warn("读取问诊总结提示词版本失败（忽略）", ex);
            return "";
        }
    }

    /** 一次模型调用的产物：正文 + 真实模型编码（落库用）。 */
    private record Answer(String text, String modelCode) {
    }

    /**
     * 发起一次摘要调用。
     *
     * <p>必须用 {@code messages(...)} 而不是 {@code user(...)}：后者会把入参当模板渲染，
     * 报告正文里的花括号会被 ST 渲染器当变量表达式，把这次生成变成一次异常。</p>
     */
    private Answer call(String system, ConsultSummaryInput input) {
        ChatClient client = clients.utilityClient();
        ChatOptions.Builder<?> options =
                sceneModelResolver.hasOverrides(SceneCode.CONSULT_SUMMARY)
                        ? sceneModelResolver.optionsFor(SceneCode.CONSULT_SUMMARY)
                        : null;
        var requestSpec =
                client.prompt()
                        .messages(new SystemMessage(system), new UserMessage(userText(input)));
        if (options != null) {
            requestSpec = requestSpec.options(options);
        }
        var spec = requestSpec;
        var response = AiCallContext.run(new AiCallContext.Call(SceneCode.CONSULT_SUMMARY, null, null),
                () -> spec.call().chatResponse());
        if (response == null
                || response.getResult() == null
                || response.getResult().getOutput() == null) {
            return new Answer(null, "");
        }
        String modelCode =
                response.getMetadata() == null || response.getMetadata().getModel() == null
                        ? ""
                        : response.getMetadata().getModel();
        return new Answer(response.getResult().getOutput().getText(), modelCode);
    }

    /** 拼给模型的用户消息：主题一行 + 带标签的报告正文 + （可选）同期健康数据快照。 */
    private String userText(ConsultSummaryInput input) {
        StringBuilder sb = new StringBuilder();
        sb.append("问诊单主题：").append(input.topic() == null ? "" : input.topic()).append("\n\n");
        sb.append(input.reportText());
        if (input.dataSnapshotJson() != null && !input.dataSnapshotJson().isBlank()
                && !"{}".equals(input.dataSnapshotJson())) {
            sb.append("\n\n【同期健康数据】\n").append(input.dataSnapshotJson());
        }
        return sb.toString();
    }
}
