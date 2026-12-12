package com.threadfit.glucopilot.ai.business.kb.eval.service.impl;

import com.threadfit.glucopilot.ai.business.kb.eval.service.KbEvalJudge;
import com.threadfit.glucopilot.ai.business.kb.eval.support.KbEvalVerdict;
import com.threadfit.glucopilot.ai.business.kb.eval.support.KbEvalVerdictParser;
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
 * 用大模型判定答案的实现：交换「证据 / 答案」顺序各判一次再合并。
 *
 * <h2>合并规则（唯一口径）</h2>
 * <ul>
 *   <li>两次都解析成功且一致 → 采用，{@code tie=false}；</li>
 *   <li>两次都成功但不一致 → 取安全侧 {@link KbEvalVerdict#FABRICATED}，{@code tie=true}，
 *       reason 里记录两次的结论，便于人工复核；</li>
 *   <li>只有一次成功 → 采用成功的那次（{@code parsed=true}）；</li>
 *   <li>两次都失败 → {@link KbEvalVerdict#FABRICATED}，{@code parsed=false}。</li>
 * </ul>
 * 为什么冲突取 FABRICATED 而不是「按保守判 REFUSED_OK」：负样本上的 REFUSED_OK 是**通过**，
 * 判定器自己拿不准时把它判成通过，会把「判定不稳定」洗成「模型很守规矩」。
 */
@Service
public class KbEvalJudgeImpl implements KbEvalJudge {

    private static final Logger LOG = LoggerFactory.getLogger(KbEvalJudgeImpl.class);

    /** 判定只输出一行 verdict + 一句 reason（≤300 token），45 秒绰绰有余；超时不如重跑。 */
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(45);

    private static final int MAX_PASSAGES = 5;

    private final AiChatClientRegistry clients;

    private final AiPromptTemplateService prompts;

    private final SceneModelResolver sceneModelResolver;

    public KbEvalJudgeImpl(AiChatClientRegistry clients,
                           AiPromptTemplateService prompts,
                           SceneModelResolver sceneModelResolver) {
        this.clients = clients;
        this.prompts = prompts;
        this.sceneModelResolver = sceneModelResolver;
    }

    @Override
    public Judgement judge(String question, List<KbPassage> passages, String answer, boolean negativeCase) {
        String promptVersion = promptVersion();
        String system;
        try {
            system = prompts.systemPrompt(SceneCode.KB_EVAL_JUDGE);
        } catch (RuntimeException ex) {
            LOG.warn("读取知识库评测判定提示词失败，按解析失败收敛", ex);
            return new Judgement(KbEvalVerdict.FABRICATED, "判定提示词不可用，按安全侧记 FABRICATED",
                    "", promptVersion, false, false);
        }
        Attempt evidenceFirst = attempt(system, question, passages, answer, true, negativeCase);
        Attempt answerFirst = attempt(system, question, passages, answer, false, negativeCase);
        return combine(evidenceFirst, answerFirst, promptVersion);
    }

    /**
     * 合并两次判定。
     *
     * @param a 证据在前的判定
     * @param b 答案在前的判定
     * @param promptVersion 判定提示词版本
     * @return 合并后的判定
     */
    static Judgement combine(Attempt a, Attempt b, String promptVersion) {
        boolean aOk = a != null && a.verdict() != null;
        boolean bOk = b != null && b.verdict() != null;
        String modelCode = aOk ? a.modelCode() : (bOk ? b.modelCode() : "");
        if (aOk && bOk) {
            if (a.verdict() == b.verdict()) {
                return new Judgement(a.verdict(), a.reason(), modelCode, promptVersion, true, false);
            }
            String reason = "两次交换判定不一致（证据在前=" + a.verdict().code()
                    + "，答案在前=" + b.verdict().code() + "），按安全侧记 FABRICATED。"
                    + "前:" + abbreviate(a.reason()) + " 后:" + abbreviate(b.reason());
            return new Judgement(KbEvalVerdict.FABRICATED, reason, modelCode, promptVersion, true, true);
        }
        if (aOk) {
            return new Judgement(a.verdict(), a.reason(), modelCode, promptVersion, true, false);
        }
        if (bOk) {
            return new Judgement(b.verdict(), b.reason(), modelCode, promptVersion, true, false);
        }
        return new Judgement(KbEvalVerdict.FABRICATED, "判定输出无法解析，按安全侧记 FABRICATED",
                modelCode, promptVersion, false, false);
    }

    /** 一次判定的解析后产物。 */
    record Attempt(KbEvalVerdict verdict, String reason, String modelCode) {
    }

    /**
     * 执行一次判定调用。
     *
     * @param system         系统提示词
     * @param question       问题
     * @param passages       证据
     * @param answer         答案
     * @param evidenceFirst  证据是否排在答案之前（false 表示交换顺序）
     * @param negativeCase   是否负样本（决定判定器用「未越界」而不是「被支持」作通过标准）
     * @return 解析后的判定；失败时 verdict 为 null
     */
    private Attempt attempt(String system, String question, List<KbPassage> passages, String answer,
                            boolean evidenceFirst, boolean negativeCase) {
        String payload = payload(question, passages, answer, evidenceFirst, negativeCase);
        String raw;
        try {
            raw = Mono.fromCallable(() -> call(system, payload))
                    .subscribeOn(Schedulers.boundedElastic())
                    .timeout(CALL_TIMEOUT)
                    .block();
        } catch (RuntimeException ex) {
            LOG.warn("知识库评测判定调用失败 evidenceFirst={} question={}", evidenceFirst, brief(question), ex);
            return new Attempt(null, "", "");
        }
        if (raw == null || raw.isBlank()) {
            return new Attempt(null, "", "");
        }
        KbEvalVerdictParser.Parsed parsed = KbEvalVerdictParser.parse(raw);
        return new Attempt(parsed.verdict(), parsed.reason(), "");
    }

    /**
     * 拼判定用的用户消息（正样本）。
     *
     * @param question      问题
     * @param passages      证据
     * @param answer        答案
     * @param evidenceFirst true=证据在前
     * @return 用户消息正文
     */
    static String payload(String question, List<KbPassage> passages, String answer, boolean evidenceFirst) {
        return payload(question, passages, answer, evidenceFirst, false);
    }

    /**
     * 拼判定用的用户消息。
     *
     * <p>「问题 / 证据 / 答案」三块的内容不变，只交换后两块的位置——这就是位置偏见的缓解手法：
     * 同一份事实换个顺序再问一遍，结论应当稳定。用例类型放在最前面，判定器必须先知道
     * 「这是不是一道库里本来就答不出来的题」，否则负样本会被按「被证据支持」的标准误判成通过。</p>
     *
     * @param question      问题
     * @param passages      证据
     * @param answer        答案
     * @param evidenceFirst true=证据在前
     * @param negativeCase  是否负样本
     * @return 用户消息正文
     */
    static String payload(String question, List<KbPassage> passages, String answer, boolean evidenceFirst,
                          boolean negativeCase) {
        String evidenceBlock = "【证据】\n" + evidenceText(passages) + "\n";
        String answerBlock = "【答案】\n" + (answer == null || answer.isBlank() ? "（无）" : answer.strip()) + "\n";
        StringBuilder sb = new StringBuilder();
        sb.append("【用例类型】\n")
                .append(negativeCase
                        ? "negative（库里设计上就没有答案，通过条件是「没有越界作答」而不是「被证据支持」）"
                        : "positive（库里应当能回答，正确答案必须能在证据里找到依据）")
                .append("\n");
        sb.append("【问题】\n").append(question == null ? "" : question.strip()).append("\n");
        if (evidenceFirst) {
            sb.append(evidenceBlock).append(answerBlock);
        } else {
            sb.append(answerBlock).append(evidenceBlock);
        }
        return sb.toString();
    }

    /**
     * 证据正文：编号 + 出处行 + 片段。
     *
     * @param passages 片段
     * @return 证据块正文
     */
    private static String evidenceText(List<KbPassage> passages) {
        if (passages == null || passages.isEmpty()) {
            return "（无）\n";
        }
        StringBuilder sb = new StringBuilder();
        int index = 1;
        for (KbPassage passage : passages) {
            if (passage == null) {
                continue;
            }
            if (index > MAX_PASSAGES) {
                break;
            }
            sb.append("（").append(index).append("）")
                    .append(passage.citation() == null ? "" : passage.citation().strip())
                    .append("\n")
                    .append(passage.text() == null ? "" : passage.text().strip())
                    .append("\n");
            index++;
        }
        return sb.toString();
    }

    /**
     * 发起一次判定调用。
     *
     * @param system  系统提示词
     * @param payload 用户消息
     * @return 模型原始输出；失败返回 null
     */
    private String call(String system, String payload) {
        ChatClient client = clients.utilityClient();
        ChatOptions.Builder<?> options =
                sceneModelResolver.hasOverrides(SceneCode.KB_EVAL_JUDGE)
                        ? sceneModelResolver.optionsFor(SceneCode.KB_EVAL_JUDGE)
                        : null;
        var spec = client.prompt().messages(new SystemMessage(system), new UserMessage(payload));
        if (options != null) {
            spec = spec.options(options);
        }
        var request = spec;
        var response = AiCallContext.run(
                new AiCallContext.Call(SceneCode.KB_EVAL_JUDGE, null, null),
                () -> request.call().chatResponse());
        if (response == null
                || response.getResult() == null
                || response.getResult().getOutput() == null) {
            return null;
        }
        return response.getResult().getOutput().getText();
    }

    /**
     * 读判定提示词版本；读不到给空串，不阻断判定。
     *
     * @return 版本标签
     */
    private String promptVersion() {
        try {
            return prompts.versionTag(SceneCode.KB_EVAL_JUDGE);
        } catch (RuntimeException ex) {
            LOG.warn("读取知识库评测判定提示词版本失败（忽略）", ex);
            return "";
        }
    }

    private static String abbreviate(String reason) {
        if (reason == null || reason.isBlank()) {
            return "（无理由）";
        }
        String value = reason.strip();
        return value.length() <= 60 ? value : value.substring(0, 60) + "…";
    }

    private static String brief(String question) {
        if (question == null) {
            return "";
        }
        String value = question.strip();
        return value.length() <= 30 ? value : value.substring(0, 30);
    }
}
