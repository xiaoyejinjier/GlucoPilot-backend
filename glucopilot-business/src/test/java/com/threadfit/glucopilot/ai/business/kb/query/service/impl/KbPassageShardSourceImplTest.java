package com.threadfit.glucopilot.ai.business.kb.query.service.impl;

import com.threadfit.glucopilot.ai.business.chat.dto.ChatContextShard;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbQueryLogMapper;
import com.threadfit.glucopilot.ai.business.kb.query.dto.KbPassageShardRow;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * kb_passage 分片的翻译层：检索记录 → 分片。
 *
 * <p>这里守三件事：<b>键里带 kb_query_log.id</b>（前端能据此回查证据）、
 * <b>null 当 0</b>（V121 之前的历史行）、<b>失败给空列表而不是抛</b>
 * （分片是旁路观测，不能否决这一轮回复）。
 */
class KbPassageShardSourceImplTest {

    private static final Long USER_ID = 7L;

    private static final Long MSG_ID = 42L;

    private static KbPassageShardRow row(Long id, Integer tokens) {
        KbPassageShardRow row = new KbPassageShardRow();
        row.setId(id);
        row.setInjectedTokens(tokens);
        return row;
    }

    @Test
    void 每次检索翻译成一片且键里带检索记录id() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        when(mapper.selectPassageShards(USER_ID, MSG_ID, 4))
                .thenReturn(List.of(row(77L, 120), row(78L, 80)));

        List<ChatContextShard> shards = new KbPassageShardSourceImpl(mapper).shardsFor(USER_ID, MSG_ID);

        assertThat(shards).hasSize(2);
        assertThat(shards.get(0).contextType()).isEqualTo(ChatContextShard.TYPE_KB_PASSAGE);
        assertThat(shards.get(0).contextKey()).isEqualTo("kb_passage:77");
        assertThat(shards.get(0).tokenEstimate()).isEqualTo(120);
        assertThat(shards.get(0).sortNo()).isEqualTo(ChatContextShard.SORT_KB_PASSAGE);
        assertThat(shards.get(1).contextKey()).isEqualTo("kb_passage:78");
    }

    @Test
    void 历史行缺注入token时按零处理但仍然出一片() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        when(mapper.selectPassageShards(USER_ID, MSG_ID, 4)).thenReturn(List.of(row(77L, null)));

        List<ChatContextShard> shards = new KbPassageShardSourceImpl(mapper).shardsFor(USER_ID, MSG_ID);

        // 条数忠实于事实（确实检索过一次），token 只是估算，缺了就记 0
        assertThat(shards).hasSize(1);
        assertThat(shards.get(0).tokenEstimate()).isZero();
    }

    @Test
    void 没有检索记录时返回空列表() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        when(mapper.selectPassageShards(anyLong(), anyLong(), anyInt())).thenReturn(List.of());

        assertThat(new KbPassageShardSourceImpl(mapper).shardsFor(USER_ID, MSG_ID)).isEmpty();
    }

    @Test
    void 缺用户或消息时不打库() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        KbPassageShardSourceImpl source = new KbPassageShardSourceImpl(mapper);

        assertThat(source.shardsFor(null, MSG_ID)).isEmpty();
        assertThat(source.shardsFor(USER_ID, null)).isEmpty();
        verifyNoInteractions(mapper);
    }

    @Test
    void 查询异常时返回空列表而不是抛() {
        KbQueryLogMapper mapper = mock(KbQueryLogMapper.class);
        when(mapper.selectPassageShards(anyLong(), anyLong(), anyInt()))
                .thenThrow(new IllegalStateException("kb_query_log 不可用"));

        assertThat(new KbPassageShardSourceImpl(mapper).shardsFor(USER_ID, MSG_ID)).isEmpty();
    }
}
