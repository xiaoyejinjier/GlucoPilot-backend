package com.threadfit.glucopilot.ai.business.kb.vector;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link InMemoryVectorStore} 的语义测试。
 *
 * <p>这些用例同时是 {@link PgVectorStore} 的<b>契约</b>：两种实现的排序、过滤、隔离规则
 * 必须一致，否则同一段检索代码在单测里通过、上线后阈值判断相反。PG 侧的等价断言在
 * {@code PgVectorStoreLiveTest}（需要真实 PG，默认跳过）。</p>
 */
class InMemoryVectorStoreTest {

    private static final String MODEL = "text-embedding-v3";

    /** 三个正交方向，余弦相似度可以直接手算：同向 1.0、正交 0、反向 -1。 */
    private static float[] vec(int dim, int axis, float scale) {
        float[] v = new float[dim];
        v[axis] = scale;
        return v;
    }

    private static KbVector row(long chunkId, long docId, String category, float[] embedding) {
        return new KbVector(chunkId, docId, 1, category, embedding);
    }

    private static KbVectorQuery query(float[] embedding, List<String> categories, int limit) {
        return new KbVectorQuery(embedding, MODEL, categories, limit);
    }

    @Test
    @DisplayName("检索应按余弦相似度降序返回，最像的排第一")
    void shouldRankByCosineSimilarity() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsertAll(MODEL, List.of(
                row(1L, 10L, "MEDICAL", vec(4, 0, 1f)),   // 与查询同向
                row(2L, 10L, "MEDICAL", vec(4, 1, 1f)),   // 正交
                row(3L, 10L, "MEDICAL", vec(4, 0, -1f)))); // 反向

        List<KbVectorHit> hits = store.search(query(vec(4, 0, 1f), List.of(), 10));

        assertThat(hits).extracting(KbVectorHit::chunkId).containsExactly(1L, 2L, 3L);
        assertThat(hits.get(0).score()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(hits.get(1).score()).isCloseTo(0.0, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(hits.get(2).score()).isCloseTo(-1.0, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    @DisplayName("limit 应只截断结果，不影响排序")
    void shouldRespectLimit() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsertAll(MODEL, List.of(
                row(1L, 10L, "MEDICAL", vec(4, 0, 1f)),
                row(2L, 10L, "MEDICAL", vec(4, 0, 0.5f)),
                row(3L, 10L, "MEDICAL", vec(4, 1, 1f))));

        assertThat(store.search(query(vec(4, 0, 1f), List.of(), 2)))
                .extracting(KbVectorHit::chunkId)
                .containsExactly(1L, 2L);
    }

    @Test
    @DisplayName("category 过滤生效；不传类别表示不限")
    void shouldFilterByCategory() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsertAll(MODEL, List.of(
                row(1L, 10L, "MEDICAL", vec(4, 0, 1f)),
                row(2L, 20L, "PRODUCT", vec(4, 0, 1f))));

        assertThat(store.search(query(vec(4, 0, 1f), List.of("PRODUCT"), 10)))
                .extracting(KbVectorHit::chunkId)
                .containsExactly(2L);
        assertThat(store.search(query(vec(4, 0, 1f), List.of(), 10))).hasSize(2);
    }

    @Test
    @DisplayName("不同 embedding 模型的向量不能互相检索到")
    void shouldIsolateByEmbedModel() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsertAll(MODEL, List.of(row(1L, 10L, "MEDICAL", vec(4, 0, 1f))));

        KbVectorQuery otherModel = new KbVectorQuery(vec(4, 0, 1f), "bge-m3", List.of(), 10);

        assertThat(store.search(otherModel)).isEmpty();
    }

    @Test
    @DisplayName("按文档删除只删该文档的向量")
    void shouldDeleteByDoc() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsertAll(MODEL, List.of(
                row(1L, 10L, "MEDICAL", vec(4, 0, 1f)),
                row(2L, 10L, "MEDICAL", vec(4, 1, 1f)),
                row(3L, 20L, "MEDICAL", vec(4, 2, 1f))));

        assertThat(store.deleteByDoc(10L)).isEqualTo(2);
        assertThat(store.size()).isEqualTo(1);
        assertThat(store.search(query(vec(4, 2, 1f), List.of(), 10)))
                .extracting(KbVectorHit::chunkId)
                .containsExactly(3L);
    }

    @Test
    @DisplayName("按版本删除时应保留复用的 chunkId（同版本、同模型内）")
    void shouldKeepReusedChunksWhenDeletingOthers() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsertAll(MODEL, List.of(
                row(1L, 10L, "MEDICAL", vec(4, 0, 1f)),
                row(2L, 10L, "MEDICAL", vec(4, 1, 1f)),
                row(3L, 10L, "MEDICAL", vec(4, 2, 1f))));

        assertThat(store.deleteByDocVersionExcept(10L, 1, MODEL, List.of(1L, 3L))).isEqualTo(1);
        assertThat(store.size()).isEqualTo(2);
    }

    @Test
    @DisplayName("同一 chunkId 再写入应覆盖而不是新增")
    void shouldOverwriteOnUpsert() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsertAll(MODEL, List.of(row(1L, 10L, "MEDICAL", vec(4, 0, 1f))));
        store.upsertAll(MODEL, List.of(row(1L, 10L, "MEDICAL", vec(4, 1, 1f))));

        assertThat(store.size()).isEqualTo(1);
        assertThat(store.search(query(vec(4, 1, 1f), List.of(), 10)).get(0).score())
                .isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    @DisplayName("维度与查询不一致时应立刻报错，而不是静默无结果")
    void shouldFailOnDimensionMismatch() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsertAll(MODEL, List.of(row(1L, 10L, "MEDICAL", vec(4, 0, 1f))));

        assertThatThrownBy(() -> store.search(query(vec(8, 0, 1f), List.of(), 10)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("维度");
    }

    @Test
    @DisplayName("零向量与其他向量不可比，相似度按 0 处理")
    void shouldTreatZeroVectorAsNoSimilarity() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsertAll(MODEL, List.of(row(1L, 10L, "MEDICAL", new float[4])));

        assertThat(store.search(query(vec(4, 0, 1f), List.of(), 10)).get(0).score()).isZero();
    }
}
