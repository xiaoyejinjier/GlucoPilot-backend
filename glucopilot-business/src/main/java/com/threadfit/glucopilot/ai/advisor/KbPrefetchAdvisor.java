package com.threadfit.glucopilot.ai.advisor;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbRetriever;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbQueryRewriter;
import com.threadfit.glucopilot.ai.business.kb.query.dto.KbQueryRecord;
import com.threadfit.glucopilot.ai.business.kb.query.service.KbQueryRecorder;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbTriggerRules;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

/**
 * 知识库预检索：命中硬规则就先查一次，把结果放进本轮上下文（T5）。
 *
 * <h2>为什么不用"让模型自己调工具"</h2>
 * 工具是"可选能力"，模型可以选择不调；我们实测过它会在明确该查的时候直接答。
 * 这个 advisor 把"要不要查"从模型手里拿走：命中词表/症状词就查，然后告诉模型
 * 「这是系统替你查到的资料」。工具仍然保留——模型觉得不够可以再调一次做深挖。
 *
 * <h2>为什么插在最后一条消息之前</h2>
 * 装配顺序是「场景提示词 → 记忆/摘要 → 历史 → 本轮」。预检索结果属于<b>本轮</b>的证据，
 * 必须贴着本轮用户消息；若插到历史之前，模型会把它当旧上下文，而前缀（提示词/记忆/历史）
 * 保持不动，前缀缓存也仍然有效。
 *
 * <h2>为什么比记忆 advisor 晚</h2>
 * 记忆装配决定"这轮还剩多少预算"，预检索要吃的是剩下的预算；顺序反过来会让
 * 记忆看到的是还没被知识库挤过的数字。
 *
 * <h2>失败语义</h2>
 * 检索异常、无结果、未命中、没有会话信息——一律<b>什么都不插</b>并继续对话。
 * 知识库是增强，不是前置条件；更不该因为它让一次正常对话失败。
 */
@Slf4j
@Component
public class KbPrefetchAdvisor implements CallAdvisor, StreamAdvisor {

    /** 插进上下文的那段文字的固定开头：幂等判断与排障都靠它。 */
    public static final String PREFIX = "【知识库预检索】";

    /** 排在记忆 advisor 之后（数字大 = 靠后执行）。 */
    private static final int ORDER = Advisor.DEFAULT_CHAT_MEMORY_PRECEDENCE_ORDER + 5;

    /** 预检索条数：够用就行，多了会挤占历史。 */
    private static final int TOP_K = 3;

    /** 单条最多保留多少字：与工具结果同量级，避免一段话吃掉整轮预算。 */
    private static final int PASSAGE_MAX_CHARS = 260;

    private static final String HEADER = PREFIX + "系统在你回答前自动检索了知识库，结果如下。"
            + "引用时请说明出处（《标题》与小节）；如果这些内容与用户问题无关，请忽略，并说明知识库未收录相关内容。"
            + "与用户个人档案冲突时，一律以档案为准。\n";

    private final KbTriggerRules triggerRules;

    private final KbRetriever retriever;

    private final KbQueryRewriter queryRewriter;

    /** 预检索也是「一次检索」，必须与工具检索一样留审计：否则审计页看不到、证据分片补不出来。 */
    private final KbQueryRecorder queryRecorder;

    public KbPrefetchAdvisor(KbTriggerRules triggerRules, KbRetriever retriever, KbQueryRewriter queryRewriter,
                             KbQueryRecorder queryRecorder) {
        this.triggerRules = triggerRules;
        this.retriever = retriever;
        this.queryRewriter = queryRewriter;
        this.queryRecorder = queryRecorder;
    }

    @Override
    public String getName() {
        return "KbPrefetchAdvisor";
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        return chain.nextCall(withPrefetch(request));
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return chain.nextStream(withPrefetch(request));
    }

    private ChatClientRequest withPrefetch(ChatClientRequest request) {
        List<Message> messages = request.prompt().getInstructions();
        if (messages == null || messages.isEmpty()) {
            return request;
        }
        // 幂等：同一次请求可能被重试/重放，已经插过就不再插第二段
        for (Message message : messages) {
            if (message instanceof SystemMessage system && system.getText() != null
                    && system.getText().startsWith(PREFIX)) {
                return request;
            }
        }
        String question = lastUserText(messages);
        if (question == null) {
            return request;
        }
        Long sessionId = longParam(request, ChatMemory.CONVERSATION_ID);
        if (sessionId == null) {
            // 无状态调用（摘要压缩、审核等）不预检索：它们不是"在跟用户对话"
            return request;
        }
        if (!triggerRules.decide(question).hit()) {
            return request;
        }
        // 指代改写只在这里做：多轮里的「它/这个」靠上一轮补全，模型调工具时通常已经自己改写过了
        String effective = queryRewriter.rewrite(question, sessionId);
        String block = render(retrieve(effective, sessionId, request));
        if (block == null) {
            return request;
        }
        List<Message> mutated = new ArrayList<>(messages);
        // 插在最后一条之前：装配顺序是「提示词 → 记忆/摘要 → 历史 → 本轮」
        mutated.add(mutated.size() - 1, new SystemMessage(block));
        return request.mutate()
                .prompt(new Prompt(mutated, request.prompt().getOptions()))
                .build();
    }

    private KbRetrieveResult retrieve(String question, Long sessionId, ChatClientRequest request) {
        try {
            KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of(question, null, TOP_K));
            recordAudit(request, sessionId, question, result);
            return result;
        } catch (RuntimeException e) {
            log.warn("知识库预检索失败，本轮不注入资料：{}", e.toString());
            return null;
        }
    }

    /**
     * 给这次预检索补一条审计。
     * <p>
     * 与工具检索的差别只在"谁触发的"：这里是系统替模型查，必须记成同一张表的行，
     * 否则事后无法回答「这条回答引用的资料是哪次检索给的」——{@code selectPassageShards}
     * 按 {@code (user_id, message_id)} 反查，没有行就是空分片。
     * <p>
     * 失败只 WARN：审计是旁路，不能因为写日志失败让用户问不了问题（与 {@code KbQueryRecorderImpl} 同口径）。
     */
    private void recordAudit(ChatClientRequest request, Long sessionId, String query, KbRetrieveResult result) {
        try {
            queryRecorder.record(new KbQueryRecord(
                    longParam(request, ChatMemoryAdvisorParams.USER_ID),
                    sessionId,
                    longParam(request, ChatMemoryAdvisorParams.USER_MESSAGE_ID),
                    query,
                    null,
                    result));
        } catch (RuntimeException e) {
            log.warn("知识库预检索审计写入失败（不影响本次回答）：{}", e.toString());
        }
    }

    private static String render(KbRetrieveResult result) {
        if (result == null || result.passages() == null || result.passages().isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder(HEADER);
        int index = 1;
        for (KbPassage passage : result.passages()) {
            String text = passage.text() == null ? "" : passage.text().trim();
            if (text.isEmpty()) {
                continue;
            }
            if (text.length() > PASSAGE_MAX_CHARS) {
                text = text.substring(0, PASSAGE_MAX_CHARS) + "…";
            }
            builder.append(index++).append(". ").append(passage.citation()).append('：').append(text).append('\n');
        }
        if (index == 1) {
            return null;
        }
        if (result.degraded()) {
            builder.append("（本次只做了词法检索，语义检索不可用。）\n");
        }
        return builder.toString();
    }

    /** 最后一条用户消息的文本：没有就返回 null（不预检索）。 */
    private static String lastUserText(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof UserMessage user) {
                String text = user.getText();
                if (text != null && !text.isBlank()) {
                    return text.trim();
                }
                return null;
            }
        }
        return null;
    }

    private static Long longParam(ChatClientRequest request, String key) {
        Object value = request.context().get(key);
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            log.warn("advisor 参数 {} 不是合法数字：{}", key, value);
            return null;
        }
    }
}
