package com.threadfit.glucopilot.ai.business.kb.vector;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link PgVectorStore} 中<b>不需要数据库</b>的那部分逻辑：schema 校验、向量字面量、维度与模型校验。
 *
 * <p>真正的 SQL 语义（upsert / 余弦排序 / 过滤 / 删除）在
 * {@link PgVectorStoreLiveTest} 里对着真实 PG 验证——那些行为没法用 mock 证明。</p>
 */
class PgVectorStoreTest {

    private static PgVectorStore store(String schema) {
        return new PgVectorStore(new JdbcTemplate(), schema, "text-embedding-v3", 4, 40);
    }

    @Test
    @DisplayName("schema 必须是合法标识符：它会被拼进 SQL")
    void shouldRejectIllegalSchema() {
        assertThatThrownBy(() -> store("vector_store; DROP TABLE x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schema");
        assertThatThrownBy(() -> store("VectorStore"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store(null))
                .isInstanceOf(IllegalArgumentException.class);
        // 合法 schema 能构造出来（不做连接：构造期不碰数据库）
        assertThat(store("vector_store")).isNotNull();
    }

    @Test
    @DisplayName("向量字面量用 pgvector 的 [a,b,c] 形式，不带空格")
    void shouldFormatVectorLiteral() {
        assertThat(PgVectorStore.literal(new float[] {1f, -0.5f, 0f}))
                .isEqualTo("[1.0,-0.5,0.0]");
    }

    @Test
    @DisplayName("NaN / Infinity 必须在写入前拦下，而不是让 PG 报错")
    void shouldRejectNonFiniteValues() {
        assertThatThrownBy(() -> PgVectorStore.literal(new float[] {1f, Float.NaN}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("有限数");
        assertThatThrownBy(() -> PgVectorStore.literal(new float[] {Float.POSITIVE_INFINITY}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("模型不一致应报错：不同模型的向量不可比较")
    void shouldRejectForeignEmbedModel() {
        PgVectorStore store = store("vector_store");

        assertThatThrownBy(() -> store.upsertAll("bge-m3",
                java.util.List.of(new KbVector(1L, 1L, 1, "MEDICAL", new float[] {1f, 0f, 0f, 0f}))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("模型不匹配");
    }

    @Test
    @DisplayName("维度不一致应报错（配置错误不能静默成'检索不到'）")
    void shouldRejectWrongDimension() {
        PgVectorStore store = store("vector_store");

        assertThatThrownBy(() -> store.upsertAll("text-embedding-v3",
                java.util.List.of(new KbVector(1L, 1L, 1, "MEDICAL", new float[] {1f, 0f, 0f}))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("维度");
    }

    @Test
    @DisplayName("空批次不触发任何 SQL")
    void shouldIgnoreEmptyBatch() {
        store("vector_store").upsertAll("text-embedding-v3", java.util.List.of());
        // 没有断言对象：能走到这里说明没有去取连接（JdbcTemplate 无 DataSource 时会 NPE）
    }
}
