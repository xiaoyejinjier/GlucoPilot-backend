package com.threadfit.glucopilot.ai.advisor;

import com.threadfit.glucopilot.ai.business.kb.query.dto.KbQueryRecord;
import com.threadfit.glucopilot.ai.business.kb.query.service.KbQueryRecorder;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbQueryRewriter;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbRetriever;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbTriggerRules;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 知识库预检索的行为约定。
 *
 * <p>其中「预检索也要留审计」这条是黑盒测试暴露出来的：预检索命中了、模型也确实引用了资料，
 * 但 {@code kb_query_log} 里没有行，于是证据分片查不到、审计页看不到这次检索。
 * 这几条用例把「检索一次 = 留一行档案」钉住。</p>
 */
class KbPrefetchAdvisorTest {

    private final KbTriggerRules triggerRules = mock(KbTriggerRules.class);

    private final KbRetriever retriever = mock(KbRetriever.class);

    private final KbQueryRewriter rewriter = mock(KbQueryRewriter.class);

    private final KbQueryRecorder recorder = mock(KbQueryRecorder.class);

    private final KbPrefetchAdvisor advisor =
            new KbPrefetchAdvisor(triggerRules, retriever, rewriter, recorder);

    @Test
    @DisplayName("命中触发词：注入资料，并以 userId/messageId 记一条检索审计")
    void recordsAuditWhenPrefetchHits() {
        when(triggerRules.decide("二甲双胍有什么副作用")).thenReturn(
                new KbTriggerRules.Trigger(true, "medical_term", List.of("二甲双胍")));
        when(rewriter.rewrite("二甲双胍有什么副作用", 8L)).thenReturn("二甲双胍 副作用");
        when(retriever.retrieve(any(KbRetrieveQuery.class))).thenReturn(result());

        ChatClientRequest advised = advise(request("二甲双胍有什么副作用", 8L, 2L, 59L));

        List<Message> messages = advised.prompt().getInstructions();
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).getText()).startsWith(KbPrefetchAdvisor.PREFIX);
        assertThat(messages.get(0).getText()).contains("《二甲双胍用药说明》");
        assertThat(messages.get(1).getText()).isEqualTo("二甲双胍有什么副作用");

        ArgumentCaptor<KbQueryRecord> captured = ArgumentCaptor.forClass(KbQueryRecord.class);
        verify(recorder).record(captured.capture());
        KbQueryRecord record = captured.getValue();
        assertThat(record.userId()).isEqualTo(2L);
        assertThat(record.sessionId()).isEqualTo(8L);
        assertThat(record.messageId()).isEqualTo(59L);
        assertThat(record.query()).isEqualTo("二甲双胍 副作用");
        assertThat(record.category()).isNull();
    }

    @Test
    @DisplayName("没命中触发词：不检索、不写审计、不改动消息")
    void skipsWhenTriggerMisses() {
        when(triggerRules.decide(anyString())).thenReturn(new KbTriggerRules.Trigger(false, null, List.of()));

        ChatClientRequest advised = advise(request("今天好热", 8L, 2L, 60L));

        assertThat(advised.prompt().getInstructions()).hasSize(1);
        verify(retriever, never()).retrieve(any());
        verify(recorder, never()).record(any());
    }

    @Test
    @DisplayName("检索抛异常：照常放行，且不留半条审计")
    void degradesWhenRetrieverFails() {
        when(triggerRules.decide(anyString())).thenReturn(
                new KbTriggerRules.Trigger(true, "medical_term", List.of("二甲双胍")));
        when(rewriter.rewrite(anyString(), eq(8L))).thenReturn("二甲双胍 副作用");
        when(retriever.retrieve(any(KbRetrieveQuery.class))).thenThrow(new IllegalStateException("pg down"));

        ChatClientRequest advised = advise(request("二甲双胍有什么副作用", 8L, 2L, 59L));

        assertThat(advised.prompt().getInstructions()).hasSize(1);
        verify(recorder, never()).record(any());
    }

    @Test
    @DisplayName("没有会话 ID 的无状态调用：不预检索（摘要、审核这类不算对话）")
    void skipsWhenNoSession() {
        ChatClientRequest request = ChatClientRequest.builder()
                .prompt(new Prompt(List.of(new UserMessage("二甲双胍有什么副作用"))))
                .context(new HashMap<>())
                .build();

        ChatClientRequest advised = advise(request);

        assertThat(advised.prompt().getInstructions()).hasSize(1);
        verify(retriever, never()).retrieve(any());
        verify(recorder, never()).record(any());
    }

    private ChatClientRequest advise(ChatClientRequest request) {
        AtomicReference<ChatClientRequest> seen = new AtomicReference<>();
        CallAdvisorChain chain = mock(CallAdvisorChain.class);
        when(chain.nextCall(any())).thenAnswer(invocation -> {
            seen.set(invocation.getArgument(0));
            return mock(ChatClientResponse.class);
        });
        advisor.adviseCall(request, chain);
        return seen.get();
    }

    private static ChatClientRequest request(String question, Long sessionId, Long userId, Long messageId) {
        Map<String, Object> context = new HashMap<>();
        context.put(ChatMemory.CONVERSATION_ID, String.valueOf(sessionId));
        context.put(ChatMemoryAdvisorParams.USER_ID, userId);
        context.put(ChatMemoryAdvisorParams.USER_MESSAGE_ID, messageId);
        return ChatClientRequest.builder()
                .prompt(new Prompt(List.of(new UserMessage(question))))
                .context(context)
                .build();
    }

    private static KbRetrieveResult result() {
        KbPassage passage = new KbPassage(3L, 2, 41L, "二甲双胍用药说明", "MEDICAL", "v2.0",
                "二甲双胍用药说明 > 常见不良反应", "胃肠道反应最常见：恶心、腹泻、腹胀。", 0.91, false);
        return new KbRetrieveResult(List.of(passage), 5, 4, false, List.of(41L), 0.91, 120L, "", 0);
    }
}
