package com.threadfit.glucopilot.ai.business.kb.query.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.threadfit.glucopilot.ai.business.chat.entity.ChatMessage;
import com.threadfit.glucopilot.ai.business.chat.mapper.ChatMessageMapper;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbQueryLog;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbQueryLogMapper;
import com.threadfit.glucopilot.ai.business.kb.query.dto.KbQueryRecord;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.common.util.JsonUtils;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * 检索审计记录器的四个容易写错的地方。
 *
 * <p>它是"排查为什么没答"的唯一原料，所以这里守的不是格式好看，而是
 * <b>回查不到原话时有兜底</b>、<b>降级与空结果不能混为一谈</b>、<b>审计失败不能连累回答</b>
 * 这三件会直接影响判断的事。
 */
class KbQueryRecorderImplTest {

    private static final long MESSAGE_ID = 24L;

    private static JsonUtils json() {
        return new JsonUtils(new JsonMapper());
    }

    private static KbPassage passage(long chunkId) {
        return new KbPassage(6L, 1, chunkId, "二甲双胍用药说明", "MEDICAL", null,
                "二甲双胍用药说明 > 用法与剂量", "起始 500mg，每日 1 次。", 0.0328, false);
    }

    private static KbRetrieveResult hit() {
        return new KbRetrieveResult(List.of(passage(11L)), 5, 5, false,
                List.of(11L, 12L), 0.0328, 37L, "以下内容来自知识库原文", 0);
    }

    @Test
    void 原话取回成功时记原话并把改写词单独存() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        ChatMessageMapper chatMapper = mock(ChatMessageMapper.class);
        ChatMessage message = new ChatMessage();
        message.setContentText("二甲双胍有什么不良反应？");
        when(chatMapper.selectById(MESSAGE_ID)).thenReturn(message);

        new KbQueryRecorderImpl(mapper, chatMapper, json()).record(new KbQueryRecord(
                7L, 19L, MESSAGE_ID, "二甲双胍常见不良反应及处理", "MEDICAL", hit()));

        ArgumentCaptor<KbQueryLog> captor = ArgumentCaptor.forClass(KbQueryLog.class);
        verify(mapper).insert(captor.capture());
        KbQueryLog row = captor.getValue();
        assertThat(row.getRawQuery()).isEqualTo("二甲双胍有什么不良反应？");
        assertThat(row.getRewrittenQuery()).isEqualTo("二甲双胍常见不良反应及处理");
        assertThat(row.getHit()).isEqualTo(1);
        assertThat(row.getDegraded()).isNull();
        assertThat(row.getSelectedIds()).isEqualTo("[11]");
        assertThat(row.getFusedIds()).isEqualTo("[11,12]");
        assertThat(row.getTopScore()).isNotNull();
        assertThat(row.getLatencyMs()).isEqualTo(37);
        assertThat(row.getSessionId()).isEqualTo(19L);
        assertThat(row.getMessageId()).isEqualTo(MESSAGE_ID);
        // V121：注入 token 是 chat_context 的 kb_passage 分片的成本来源，
        // 口径是"真正进 prompt 的那 400 字截断后"的估算，不是 chunk 全文
        assertThat(row.getInjectedTokens()).isPositive();
    }

    @Test
    void 空命中的注入token记为零而不是空() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        ChatMessageMapper chatMapper = mock(ChatMessageMapper.class);
        when(chatMapper.selectById(MESSAGE_ID)).thenReturn(null);

        new KbQueryRecorderImpl(mapper, chatMapper, json()).record(new KbQueryRecord(
                7L, 19L, MESSAGE_ID, "二甲双胍", null, KbRetrieveResult.empty("没收录")));

        ArgumentCaptor<KbQueryLog> captor = ArgumentCaptor.forClass(KbQueryLog.class);
        verify(mapper).insert(captor.capture());
        // 有值且为 0 表示"确实没注入"，与 V121 之前历史行的 null 区分开
        assertThat(captor.getValue().getInjectedTokens()).isZero();
    }

    @Test
    void 原话回查不到时退回检索词且不写改写列() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        ChatMessageMapper chatMapper = mock(ChatMessageMapper.class);
        when(chatMapper.selectById(MESSAGE_ID)).thenReturn(null);

        new KbQueryRecorderImpl(mapper, chatMapper, json()).record(new KbQueryRecord(
                7L, 19L, MESSAGE_ID, "二甲双胍禁忌", null, hit()));

        ArgumentCaptor<KbQueryLog> captor = ArgumentCaptor.forClass(KbQueryLog.class);
        verify(mapper).insert(captor.capture());
        KbQueryLog row = captor.getValue();
        // 宁可把改写词记成原话，也不要空着——空着会让"用户问了什么"统计凭空少一批
        assertThat(row.getRawQuery()).isEqualTo("二甲双胍禁忌");
        assertThat(row.getRewrittenQuery()).isNull();
        assertThat(row.getCategory()).isNull();
    }

    @Test
    void 降级与空结果要分开记() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        ChatMessageMapper chatMapper = mock(ChatMessageMapper.class);
        KbQueryRecorderImpl recorder = new KbQueryRecorderImpl(mapper, chatMapper, json());

        // 向量通道挂了：命中少是通道问题，不是内容缺失
        recorder.record(new KbQueryRecord(7L, null, null, "二甲双胍", null,
                new KbRetrieveResult(List.of(), 3, 0, true, List.of(), 0.01, 5L, "词法单路", 0)));
        // 通道正常但两路都空：这才是"知识库真没收录"
        recorder.record(new KbQueryRecord(7L, null, null, "某个没收录的主题", null,
                new KbRetrieveResult(List.of(), 0, 0, false, List.of(), 0.0, 4L, "没有收录", 0)));

        ArgumentCaptor<KbQueryLog> captor = ArgumentCaptor.forClass(KbQueryLog.class);
        verify(mapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        List<KbQueryLog> rows = captor.getAllValues();
        assertThat(rows.get(0).getDegraded()).isEqualTo(KbQueryRecorderImpl.DEGRADED_VECTOR_DOWN);
        assertThat(rows.get(0).getHit()).isZero();
        assertThat(rows.get(1).getDegraded()).isEqualTo(KbQueryRecorderImpl.DEGRADED_EMPTY);
        assertThat(rows.get(1).getHit()).isZero();
    }

    @Test
    void 写库失败不能影响检索() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        ChatMessageMapper chatMapper = mock(ChatMessageMapper.class);
        when(mapper.insert(any(KbQueryLog.class))).thenThrow(new IllegalStateException("库挂了"));

        KbQueryRecorderImpl recorder = new KbQueryRecorderImpl(mapper, chatMapper, json());

        assertThatCode(() -> recorder.record(new KbQueryRecord(
                7L, 19L, null, "二甲双胍", null, hit()))).doesNotThrowAnyException();
        verify(mapper).insert(any(KbQueryLog.class));
    }

    @Test
    void 超长原话要截到列宽以内() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        ChatMessageMapper chatMapper = mock(ChatMessageMapper.class);
        ChatMessage message = new ChatMessage();
        message.setContentText("啊".repeat(600));
        when(chatMapper.selectById(MESSAGE_ID)).thenReturn(message);

        new KbQueryRecorderImpl(mapper, chatMapper, json()).record(new KbQueryRecord(
                7L, 19L, MESSAGE_ID, "简短检索词", null, hit()));

        ArgumentCaptor<KbQueryLog> captor = ArgumentCaptor.forClass(KbQueryLog.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getRawQuery()).hasSize(500);
    }

    @Test
    void 消息被删时按检索词兜底且不抛异常() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        ChatMessageMapper chatMapper = mock(ChatMessageMapper.class);
        when(chatMapper.selectById(MESSAGE_ID)).thenThrow(new IllegalStateException("表被锁"));

        KbQueryRecorderImpl recorder = new KbQueryRecorderImpl(mapper, chatMapper, json());
        assertThatCode(() -> recorder.record(new KbQueryRecord(
                7L, 19L, MESSAGE_ID, "二甲双胍", null, hit()))).doesNotThrowAnyException();

        ArgumentCaptor<KbQueryLog> captor = ArgumentCaptor.forClass(KbQueryLog.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getRawQuery()).isEqualTo("二甲双胍");
        verify(chatMapper, never()).selectById(999L);
    }
}
