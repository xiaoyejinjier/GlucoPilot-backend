package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import com.threadfit.glucopilot.ai.business.chat.entity.ChatMessage;
import com.threadfit.glucopilot.ai.business.chat.mapper.ChatMessageMapper;
import com.threadfit.glucopilot.ai.client.AiChatClientRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 改写器的判据与失败回退。
 *
 * <p>只测「什么时候不改写」和「改写失败怎么办」——真调模型那一步的输入输出形状由提示词决定，
 * 用假模型断言它等于在测提示词措辞，价值不大（真机已在 T5 验收里覆盖）。
 */
class KbQueryRewriterImplTest {

    private final ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);

    private final AiChatClientRegistry registry = mock(AiChatClientRegistry.class);

    private final KbQueryRewriterImpl rewriter = new KbQueryRewriterImpl(messageMapper, registry);

    private static ChatMessage user(String text) {
        ChatMessage message = new ChatMessage();
        message.setMsgRole(1);
        message.setContentText(text);
        return message;
    }

    @Test
    @DisplayName("长问句不改写：不白付一次模型调用")
    void longQueryIsNotRewritten() {
        String query = "二甲双胍常见的不良反应和用药注意事项有哪些";

        assertThat(rewriter.rewrite(query, 9L)).isEqualTo(query);
        verify(messageMapper, never()).selectRecentBySession(any(), anyInt());
    }

    @Test
    @DisplayName("没有指代词不改写")
    void queryWithoutAnaphoraIsNotRewritten() {
        String query = "血糖高怎么办";

        assertThat(rewriter.rewrite(query, 9L)).isEqualTo(query);
        verify(messageMapper, never()).selectRecentBySession(any(), anyInt());
    }

    @Test
    @DisplayName("没有会话或不可用模型时原样返回")
    void missingContextReturnsRaw() {
        String query = "它有什么副作用";
        when(messageMapper.selectRecentBySession(9L, 6)).thenReturn(List.of(user("二甲双胍怎么吃")));
        when(registry.utilityAvailable()).thenReturn(false);

        assertThat(rewriter.rewrite(query, null)).isEqualTo(query);
        assertThat(rewriter.rewrite(query, 9L)).isEqualTo(query);
    }

    @Test
    @DisplayName("有指代但上次没有用户消息时也原样返回")
    void noPreviousTurnReturnsRaw() {
        String query = "这个能吃吗";
        when(messageMapper.selectRecentBySession(9L, 6)).thenReturn(List.of());

        assertThat(rewriter.rewrite(query, 9L)).isEqualTo(query);
    }

    @Test
    @DisplayName("模型调用抛异常时回退原句，不抛出")
    void modelFailureFallsBack() {
        String query = "它有什么副作用";
        when(messageMapper.selectRecentBySession(9L, 6)).thenReturn(List.of(user("二甲双胍怎么吃")));
        when(registry.utilityAvailable()).thenReturn(true);
        ChatClient client = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec spec = mock(ChatClient.ChatClientRequestSpec.class);
        when(registry.utilityClient()).thenReturn(client);
        when(client.prompt()).thenReturn(spec);
        when(spec.messages(any(org.springframework.ai.chat.messages.Message[].class))).thenReturn(spec);
        when(spec.call()).thenThrow(new IllegalStateException("rate limited"));

        assertThat(rewriter.rewrite(query, 9L)).isEqualTo(query);
    }
}
