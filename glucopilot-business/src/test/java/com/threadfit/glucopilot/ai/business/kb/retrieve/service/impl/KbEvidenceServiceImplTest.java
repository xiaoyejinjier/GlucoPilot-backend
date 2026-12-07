package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbChunk;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbQueryLogMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbVisibleVersionRow;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbEvidenceView;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.util.JsonUtils;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 展开原文的允许集合与可见性校验（T4）。
 *
 * <p>这组用例的重点不是"能取到正文"，而是<b>取不到的那些路径</b>：
 * 没检索过、id 不在集合里、文档已下线。它们是「工具会不会变成按 id 遍历知识库的后门」的判据。
 */
class KbEvidenceServiceImplTest {

    private static final Long USER_ID = 7L;
    private static final Long SESSION_ID = 19L;
    private static final long CHUNK_ID = 501L;
    private static final long DOC_ID = 8L;

    private final JsonUtils jsonUtils = new JsonUtils(new JsonMapper());

    private KbEvidenceServiceImpl service(KbQueryLogMapper queryMapper, KbChunkMapper chunkMapper,
                                          KbDocVersionMapper versionMapper) {
        return new KbEvidenceServiceImpl(queryMapper, chunkMapper, versionMapper, jsonUtils);
    }

    private static KbChunk chunk(long id, String section, String content) {
        KbChunk chunk = new KbChunk();
        chunk.setId(id);
        chunk.setDocId(DOC_ID);
        chunk.setDocVersion(1);
        chunk.setHeadingPath(section);
        chunk.setContent(content);
        return chunk;
    }

    private static KbVisibleVersionRow visible() {
        KbVisibleVersionRow row = new KbVisibleVersionRow();
        row.setDocId(DOC_ID);
        row.setDocVersion(1);
        row.setCategory("MEDICAL");
        row.setTitle("二甲双胍用药说明");
        return row;
    }

    @Test
    void 本会话还没检索过时应提示先检索() {
        KbQueryLogMapper queryMapper = mock(KbQueryLogMapper.class);
        when(queryMapper.selectLatestSelectedIds(USER_ID, SESSION_ID)).thenReturn(null);

        assertThatThrownBy(() -> service(queryMapper, mock(KbChunkMapper.class), mock(KbDocVersionMapper.class))
                .open(USER_ID, SESSION_ID, CHUNK_ID, null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("还没有检索过知识库");
    }

    @Test
    void 块不在最近一次检索结果里时拒绝展开() {
        KbQueryLogMapper queryMapper = mock(KbQueryLogMapper.class);
        when(queryMapper.selectLatestSelectedIds(USER_ID, SESSION_ID)).thenReturn("[501,502]");
        KbChunkMapper chunkMapper = mock(KbChunkMapper.class);
        when(chunkMapper.selectContentsByIds(anyList())).thenReturn(List.of(
                chunk(501L, "用法与剂量", "起始 500mg 每日一次。"),
                chunk(502L, "禁忌", "严重肾功能不全禁用。")));

        // 503 是"知识库里存在、但本次没检索到"的块：展开它就是绕过检索
        assertThatThrownBy(() -> service(queryMapper, chunkMapper, mock(KbDocVersionMapper.class))
                .open(USER_ID, SESSION_ID, 503L, null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不在本次会话的检索结果里");
    }

    @Test
    void 文档已下线时拒绝展开() {
        KbQueryLogMapper queryMapper = mock(KbQueryLogMapper.class);
        when(queryMapper.selectLatestSelectedIds(USER_ID, SESSION_ID)).thenReturn("[501]");
        KbChunkMapper chunkMapper = mock(KbChunkMapper.class);
        when(chunkMapper.selectContentsByIds(anyList())).thenReturn(List.of(
                chunk(501L, "用法与剂量", "起始 500mg 每日一次。")));
        KbDocVersionMapper versionMapper = mock(KbDocVersionMapper.class);
        when(versionMapper.selectVisible(anyList(), any())).thenReturn(List.of());

        assertThatThrownBy(() -> service(queryMapper, chunkMapper, versionMapper)
                .open(USER_ID, SESSION_ID, 501L, null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("已经下线或未发布");
    }

    @Test
    void 按块id展开返回整块正文与出处() {
        KbQueryLogMapper queryMapper = mock(KbQueryLogMapper.class);
        when(queryMapper.selectLatestSelectedIds(USER_ID, SESSION_ID)).thenReturn("[501]");
        KbChunkMapper chunkMapper = mock(KbChunkMapper.class);
        when(chunkMapper.selectContentsByIds(anyList())).thenReturn(List.of(
                chunk(501L, "用法与剂量", "起始 500mg，每日 1 次，晚餐时服用。")));
        KbDocVersionMapper versionMapper = mock(KbDocVersionMapper.class);
        when(versionMapper.selectVisible(anyList(), any())).thenReturn(List.of(visible()));

        KbEvidenceView view = service(queryMapper, chunkMapper, versionMapper)
                .open(USER_ID, SESSION_ID, 501L, null);

        assertThat(view.chunkId()).isEqualTo(501L);
        assertThat(view.title()).isEqualTo("二甲双胍用药说明");
        assertThat(view.section()).isEqualTo("用法与剂量");
        assertThat(view.text()).contains("起始 500mg");
        assertThat(view.truncated()).isFalse();
        assertThat(view.citation()).isEqualTo("《二甲双胍用药说明》 用法与剂量");
        assertThat(view.note()).contains("标出处");
    }

    @Test
    void 按引用串匹配时取到对应小节() {
        KbQueryLogMapper queryMapper = mock(KbQueryLogMapper.class);
        when(queryMapper.selectLatestSelectedIds(USER_ID, SESSION_ID)).thenReturn("[501,502]");
        KbChunkMapper chunkMapper = mock(KbChunkMapper.class);
        when(chunkMapper.selectContentsByIds(anyList())).thenReturn(List.of(
                chunk(501L, "用法与剂量", "起始 500mg。"),
                chunk(502L, "禁忌与注意事项", "严重肾功能不全禁用。")));
        KbDocVersionMapper versionMapper = mock(KbDocVersionMapper.class);
        when(versionMapper.selectVisible(anyList(), any())).thenReturn(List.of(visible()));

        KbEvidenceView view = service(queryMapper, chunkMapper, versionMapper)
                .open(USER_ID, SESSION_ID, null, "禁忌与注意事项");

        assertThat(view.chunkId()).isEqualTo(502L);
        assertThat(view.section()).isEqualTo("禁忌与注意事项");
    }

    @Test
    void 超长正文被截断并标记() {
        KbQueryLogMapper queryMapper = mock(KbQueryLogMapper.class);
        when(queryMapper.selectLatestSelectedIds(USER_ID, SESSION_ID)).thenReturn("[501]");
        KbChunkMapper chunkMapper = mock(KbChunkMapper.class);
        String longText = "甲".repeat(KbEvidenceView.MAX_TEXT_CHARS + 50);
        when(chunkMapper.selectContentsByIds(anyList())).thenReturn(List.of(chunk(501L, "小节", longText)));
        KbDocVersionMapper versionMapper = mock(KbDocVersionMapper.class);
        when(versionMapper.selectVisible(anyList(), any())).thenReturn(List.of(visible()));

        KbEvidenceView view = service(queryMapper, chunkMapper, versionMapper)
                .open(USER_ID, SESSION_ID, 501L, null);

        assertThat(view.truncated()).isTrue();
        assertThat(view.text()).hasSize(KbEvidenceView.MAX_TEXT_CHARS + 1).endsWith("…");
    }

    @Test
    void 会话信息缺失时不打库() {
        KbQueryLogMapper queryMapper = mock(KbQueryLogMapper.class);
        KbChunkMapper chunkMapper = mock(KbChunkMapper.class);
        KbEvidenceServiceImpl service = service(queryMapper, chunkMapper, mock(KbDocVersionMapper.class));

        assertThatThrownBy(() -> service.open(null, SESSION_ID, CHUNK_ID, null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("缺少会话信息");
        verify(chunkMapper, never()).selectContentsByIds(any());
        verify(queryMapper, never()).selectLatestSelectedIds(any(), eq(SESSION_ID));
    }
}
