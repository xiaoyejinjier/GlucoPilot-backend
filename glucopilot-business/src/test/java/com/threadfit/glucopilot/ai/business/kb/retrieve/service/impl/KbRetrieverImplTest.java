package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbChunk;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkLexicalRow;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbVisibleVersionRow;
import com.threadfit.glucopilot.ai.business.kb.embed.KbEmbeddingClient;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.ai.business.kb.vector.InMemoryVectorStore;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVector;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;

/**
 * 检索层的单测：全部用桩数据，不打库、不调模型。
 *
 * <p>这里是「融合 + 回源 + 裁剪」三段逻辑唯一的自动化防线——它们错了不会报错，只会让模型
 * 拿到不该看的内容，或者把最该看的排到第五位，线上很难发现。
 */
class KbRetrieverImplTest {

    private static final long DOC = 6L;

    private static final int VERSION = 1;

    private KbChunkMapper chunkMapper;

    private KbDocVersionMapper versionMapper;

    private InMemoryVectorStore vectorStore;

    private FakeEmbeddingClient embeddingClient;

    private KbRetrieverImpl retriever;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        chunkMapper = mock(KbChunkMapper.class);
        versionMapper = mock(KbDocVersionMapper.class);
        vectorStore = new InMemoryVectorStore();
        embeddingClient = new FakeEmbeddingClient();

        ObjectProvider<com.threadfit.glucopilot.ai.business.kb.vector.KbVectorStore> storeProvider =
                mock(ObjectProvider.class);
        when(storeProvider.getIfAvailable()).thenReturn(vectorStore);
        ObjectProvider<KbEmbeddingClient> clientProvider = mock(ObjectProvider.class);
        when(clientProvider.getIfAvailable()).thenReturn(embeddingClient);

        retriever = new KbRetrieverImpl(chunkMapper, versionMapper, storeProvider, clientProvider);
    }

    @Test
    @DisplayName("词法命中即可返回：向量通道缺失时降级但不失败")
    void lexicalOnlyStillWorks() {
        givenLexical(row(11L, DOC, VERSION, 3.0));
        givenContents(chunk(11L, "二甲双胍常见不良反应", "二甲双胍常见胃肠道反应。"));
        givenVisible(visible(DOC, VERSION, "MEDICAL", "二甲双胍用药说明"));
        vectorStore = new InMemoryVectorStore();
        retriever = new KbRetrieverImpl(chunkMapper, versionMapper, provider(null), provider(null));

        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", null, 3));

        assertThat(result.degraded()).isTrue();
        assertThat(result.passages()).hasSize(1);
        assertThat(result.passages().getFirst().title()).isEqualTo("二甲双胍用药说明");
        assertThat(result.passages().getFirst().headingPath()).isEqualTo("二甲双胍常见不良反应");
    }

    @Test
    @DisplayName("两路都命中的块应排在最前（RRF 按名次相加）")
    void rrfPrefersHitsInBothPaths() {
        givenLexical(row(11L, DOC, VERSION, 9.0), row(12L, DOC, VERSION, 8.0));
        vectorStore.upsertAll("m1", List.of(
                vector(12L, DOC, VERSION, new float[] {1f, 0f}),
                vector(13L, 7L, VERSION, new float[] {0.9f, 0.1f})));
        givenContents(
                chunk(11L, DOC, "只被词法命中", "正文 A"),
                chunk(12L, DOC, "两路都命中", "正文 B"),
                chunk(13L, 7L, "只被向量命中", "正文 C"));
        when(versionMapper.selectVisible(anyCollection(), any())).thenReturn(List.of(
                visible(DOC, VERSION, "MEDICAL", "文档一"),
                visible(7L, VERSION, "MEDICAL", "文档二")));

        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", null, 3));

        assertThat(result.passages()).extracting(KbPassage::chunkId).containsExactly(12L, 11L, 13L);
        assertThat(result.degraded()).isFalse();
    }

    @Test
    @DisplayName("没有发布（或已下架）的版本必须被回源校验过滤掉")
    void unpublishedVersionIsDropped() {
        givenLexical(row(11L, DOC, VERSION, 9.0));
        givenContents(chunk(11L, "节", "正文"));
        when(versionMapper.selectVisible(anyCollection(), any())).thenReturn(List.of());

        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", null, 3));

        assertThat(result.passages()).isEmpty();
        assertThat(result.note()).contains("下架");
    }

    @Test
    @DisplayName("同一篇文档最多贡献两块，避免一篇长文档占满结果")
    void atMostTwoChunksPerDoc() {
        givenLexical(
                row(11L, DOC, VERSION, 9.0),
                row(12L, DOC, VERSION, 8.0),
                row(13L, DOC, VERSION, 7.0),
                row(21L, 7L, VERSION, 6.0));
        givenContents(
                chunk(11L, "节 1", "正文 1"),
                chunk(12L, "节 2", "正文 2"),
                chunk(13L, "节 3", "正文 3"),
                chunk(21L, "另一篇", "正文 4"));
        when(versionMapper.selectVisible(anyCollection(), any())).thenReturn(List.of(
                visible(DOC, VERSION, "MEDICAL", "文档一"),
                visible(7L, VERSION, "MEDICAL", "文档二")));

        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", null, 5));

        assertThat(result.passages()).extracting(KbPassage::chunkId).containsExactly(11L, 12L, 21L);
    }

    @Test
    @DisplayName("单块正文超长要截断，并标记 truncated")
    void truncatesLongPassage() {
        givenLexical(row(11L, DOC, VERSION, 9.0));
        givenContents(chunk(11L, "节", "甲".repeat(KbRetrieverImpl.PASSAGE_MAX_CHARS + 50)));
        givenVisible(visible(DOC, VERSION, "MEDICAL", "文档"));

        KbPassage passage = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", null, 3)).passages().getFirst();

        assertThat(passage.truncated()).isTrue();
        assertThat(passage.text()).hasSize(KbRetrieverImpl.PASSAGE_MAX_CHARS + 1);
        assertThat(passage.text()).endsWith("…");
    }

    @Test
    @DisplayName("向量通道抛异常时降级为词法单路，不把异常抛给调用方")
    void vectorFailureDegrades() {
        givenLexical(row(11L, DOC, VERSION, 9.0));
        givenContents(chunk(11L, "节", "正文"));
        givenVisible(visible(DOC, VERSION, "MEDICAL", "文档"));
        KbEmbeddingClient broken = new FakeEmbeddingClient() {
            @Override
            public float[] embed(String text) {
                throw new IllegalStateException("embedding 服务不可用");
            }
        };
        retriever = new KbRetrieverImpl(chunkMapper, versionMapper, provider(vectorStore), provider(broken));

        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", null, 3));

        assertThat(result.degraded()).isTrue();
        assertThat(result.passages()).hasSize(1);
    }

    @Test
    @DisplayName("两路全空时给模型一句「没收录」，不要返回空的 items 让它自己发挥")
    void emptyResultCarriesNote() {
        givenLexical();
        givenVisible(visible(DOC, VERSION, "MEDICAL", "文档"));

        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("不存在的主题", null, 3));

        assertThat(result.isEmpty()).isTrue();
        assertThat(result.note()).contains("没有检索到");
    }

    @Test
    @DisplayName("按类别过滤：只要 MEDICAL 时不返回 PRODUCT 的块")
    void filtersByCategory() {
        givenLexical(row(11L, DOC, VERSION, 9.0), row(21L, 7L, VERSION, 8.0));
        givenContents(chunk(11L, "节", "医学"), chunk(21L, "手册", "产品"));
        when(versionMapper.selectVisible(anyCollection(), any())).thenReturn(List.of(
                visible(DOC, VERSION, "MEDICAL", "医学文档"),
                visible(7L, VERSION, "PRODUCT", "产品手册")));

        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", "MEDICAL", 5));

        assertThat(result.passages()).extracting(KbPassage::docId).containsExactly(DOC);
    }

    @Test
    @DisplayName("检索词为空直接返回提示，不打库")
    void blankQueryIsRejected() {
        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("   ", null, 3));

        assertThat(result.isEmpty()).isTrue();
        assertThat(result.note()).contains("检索词为空");
    }

    private void givenLexical(KbChunkLexicalRow... rows) {
        when(chunkMapper.searchLexical(any(), eq(KbRetrieverImpl.LEXICAL_LIMIT))).thenReturn(List.of(rows));
    }

    private void givenContents(KbChunk... chunks) {
        List<KbChunk> all = new ArrayList<>(List.of(chunks));
        when(chunkMapper.selectContentsByIds(any())).thenAnswer(invocation -> {
            List<Long> ids = new ArrayList<>((java.util.Collection<Long>) invocation.getArgument(0));
            return all.stream().filter(chunk -> ids.contains(chunk.getId())).toList();
        });
    }

    private void givenVisible(KbVisibleVersionRow... rows) {
        when(versionMapper.selectVisible(anyCollection(), any())).thenReturn(List.of(rows));
    }

    private static <T> ObjectProvider<T> provider(T value) {
        return new ObjectProvider<>() {
            @Override
            public T getObject(Object... args) {
                return value;
            }

            @Override
            public T getIfAvailable() {
                return value;
            }

            @Override
            public T getIfUnique() {
                return value;
            }

            @Override
            public T getObject() {
                return value;
            }
        };
    }

    private static KbChunkLexicalRow row(long chunkId, long docId, int version, double score) {
        KbChunkLexicalRow row = new KbChunkLexicalRow();
        row.setChunkId(chunkId);
        row.setDocId(docId);
        row.setDocVersion(version);
        row.setScore(score);
        return row;
    }

    private static KbChunk chunk(long id, String headingPath, String content) {
        return chunk(id, DOC, headingPath, content);
    }

    private static KbChunk chunk(long id, long docId, String headingPath, String content) {
        KbChunk chunk = new KbChunk();
        chunk.setId(id);
        chunk.setDocId(docId);
        chunk.setDocVersion(VERSION);
        chunk.setHeadingPath(headingPath);
        chunk.setContent(content);
        return chunk;
    }

    private static KbVector vector(long chunkId, long docId, int version, float[] embedding) {
        return new KbVector(chunkId, docId, version, "MEDICAL", embedding);
    }

    private static KbVisibleVersionRow visible(long docId, int version, String category, String title) {
        KbVisibleVersionRow row = new KbVisibleVersionRow();
        row.setDocId(docId);
        row.setDocVersion(version);
        row.setCategory(category);
        row.setTitle(title);
        return row;
    }

    /** 固定 2 维向量：与测试里写入 PG（内存实现）的维度必须一致。 */
    private static class FakeEmbeddingClient implements KbEmbeddingClient {

        @Override
        public float[] embed(String text) {
            return new float[] {1f, 0f};
        }

        @Override
        public List<float[]> embedAll(List<String> texts) {
            List<float[]> list = new ArrayList<>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                list.add(embed(texts.get(i)));
            }
            return list;
        }

        @Override
        public String model() {
            return "m1";
        }

        @Override
        public int dim() {
            return 2;
        }

        @Override
        public boolean available() {
            return true;
        }
    }

    @Test
    @DisplayName("融合后的候选要带出来，包括被「同文档 ≤2 块」裁掉的那些")
    void 命中结果要带融合候选与耗时() {
        // 同一篇文档三个块都在词法里靠前：topK=1 时最终只给 1 块，但 fusedIds 必须三块都在
        givenLexical(row(1L, DOC, VERSION, 0.9), row(2L, DOC, VERSION, 0.8), row(3L, DOC, VERSION, 0.7));
        givenVisible(visible(DOC, VERSION, "MEDICAL", "二甲双胍用药说明"));
        givenContents(chunk(1L, "常见不良反应", "胃肠道反应最常见。"), chunk(2L, "禁忌", "严重肾功能不全禁用。"),
                chunk(3L, "用法", "起始 500mg，每日 1 次。"));

        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", null, 1));

        assertThat(result.passages()).hasSize(1);
        assertThat(result.fusedIds()).hasSize(3);
        assertThat(result.fusedIds().get(0)).isEqualTo(1L);
        assertThat(result.topScore()).isGreaterThan(0.0);
        assertThat(result.latencyMs()).isGreaterThanOrEqualTo(0L);
    }

    @Test
    @DisplayName("topScore 取融合后的最高分，且随被裁剪而单调不降")
    void topScore取融合最高分() {
        givenLexical(row(1L, DOC, VERSION, 0.9), row(2L, DOC, VERSION, 0.8));
        givenVisible(visible(DOC, VERSION, "MEDICAL", "二甲双胍用药说明"));
        givenContents(chunk(1L, "常见不良反应", "胃肠道反应最常见。"), chunk(2L, "禁忌", "严重肾功能不全禁用。"));

        KbRetrieveResult one = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", null, 1));
        KbRetrieveResult two = retriever.retrieve(KbRetrieveQuery.of("二甲双胍", null, 2));

        // 两种 topK 的"第一名"是同一个块，最高分必须一致（RRF 只看名次，与取几条无关）
        assertThat(two.topScore()).isEqualTo(one.topScore());
    }

    @Test
    @DisplayName("两路都空时 fusedIds 为空、topScore 为 0，但仍要记录耗时")
    void 空结果也要带耗时() {
        KbRetrieveResult result = retriever.retrieve(KbRetrieveQuery.of("没收录的主题", null, 3));

        assertThat(result.fusedIds()).isEmpty();
        assertThat(result.topScore()).isZero();
        assertThat(result.latencyMs()).isGreaterThanOrEqualTo(0L);
        assertThat(result.note()).contains("没有收录");
    }
}