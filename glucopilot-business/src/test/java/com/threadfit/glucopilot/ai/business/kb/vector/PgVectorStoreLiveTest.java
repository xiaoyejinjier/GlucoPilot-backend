package com.threadfit.glucopilot.ai.business.kb.vector;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 对着<b>真实 PostgreSQL + pgvector</b> 验证 {@link PgVectorStore} 的 SQL 语义。
 *
 * <p>为什么必须有这一层：upsert 的 {@code ON CONFLICT}、{@code <=>} 的排序方向、
 * {@code category IN} 的绑定、{@code set_config('hnsw.ef_search')} 的有效性，
 * 都无法用 mock 证明——mock 只能证明"我们把想写的 SQL 发出去了"，不能证明库接受它。</p>
 *
 * <p>默认不跑（CI 没有 PG 实例）。本地执行：</p>
 * <pre>
 * $env:KB_PG_LIVE="true"
 * $env:KB_PG_URL="jdbc:postgresql://192.168.100.3:1188/glucopilot_vector"
 * $env:KB_PG_USERNAME="glucopilot_vector_app"
 * $env:KB_PG_PASSWORD="..."
 * mvn -B -ntp -pl glucopilot-business -am -Dtest=PgVectorStoreLiveTest -Dsurefire.failIfNoSpecifiedTests=false test
 * </pre>
 *
 * <p>测试数据全部用 {@code docId >= 900000}，跑完清干净，不碰真实文档的向量。</p>
 */
@EnabledIfEnvironmentVariable(named = "KB_PG_LIVE", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PgVectorStoreLiveTest {

    private static final String MODEL = "text-embedding-v3";
    private static final int DIM = 1024;
    private static final long DOC_A = 900_001L;
    private static final long DOC_B = 900_002L;

    private HikariDataSource dataSource;
    private PgVectorStore store;

    @BeforeAll
    void setUp() {
        dataSource = new HikariDataSource();
        dataSource.setPoolName("kb-pgvector-live-test");
        dataSource.setJdbcUrl(required("KB_PG_URL"));
        dataSource.setUsername(required("KB_PG_USERNAME"));
        dataSource.setPassword(required("KB_PG_PASSWORD"));
        dataSource.setMaximumPoolSize(2);
        dataSource.setConnectionTimeout(3000);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        store = new PgVectorStore(jdbc, "vector_store", MODEL, DIM, 40);
        store.deleteByDoc(DOC_A);
        store.deleteByDoc(DOC_B);
    }

    @AfterAll
    void tearDown() {
        if (store != null) {
            store.deleteByDoc(DOC_A);
            store.deleteByDoc(DOC_B);
        }
        if (dataSource != null) {
            dataSource.close();
        }
    }

    private static String required(String env) {
        String value = System.getenv(env);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("缺少环境变量 " + env);
        }
        return value;
    }

    /** 三个正交方向：同向 = 1.0、正交 = 0、反向 = -1，便于手算断言。 */
    private static float[] axis(int axis, float scale) {
        float[] v = new float[DIM];
        v[axis] = scale;
        return v;
    }

    @Test
    @DisplayName("真实 PG：写入后可检索，按余弦降序，分数与手算一致")
    void shouldUpsertAndRank() {
        assertThat(store.available()).isTrue();

        store.upsertAll(MODEL, List.of(
                new KbVector(900_001L, DOC_A, 1, "MEDICAL", axis(0, 1f)),
                new KbVector(900_002L, DOC_A, 1, "MEDICAL", axis(1, 1f)),
                new KbVector(900_003L, DOC_A, 1, "MEDICAL", axis(0, -1f))));

        List<KbVectorHit> hits = store.search(
                new KbVectorQuery(axis(0, 1f), MODEL, List.of(), 10));

        List<Long> ids = new ArrayList<>();
        hits.forEach(h -> ids.add(h.chunkId()));
        assertThat(ids).containsExactly(900_001L, 900_002L, 900_003L);
        assertThat(hits.get(0).score()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(hits.get(1).score()).isCloseTo(0.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(hits.get(2).score()).isCloseTo(-1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(hits.get(0).docId()).isEqualTo(DOC_A);
        assertThat(hits.get(0).category()).isEqualTo("MEDICAL");
    }

    @Test
    @DisplayName("真实 PG：同一 chunkId 再写入是覆盖，不产生第二行")
    void shouldOverwriteOnConflict() {
        store.upsertAll(MODEL, List.of(new KbVector(900_011L, DOC_A, 1, "MEDICAL", axis(2, 1f))));
        store.upsertAll(MODEL, List.of(new KbVector(900_011L, DOC_A, 2, "MEDICAL", axis(3, 1f))));

        List<KbVectorHit> hits = store.search(
                new KbVectorQuery(axis(3, 1f), MODEL, List.of(), 100));
        assertThat(hits).filteredOn(h -> h.chunkId() == 900_011L).hasSize(1);
        assertThat(hits.get(0).docVersion()).isEqualTo(2);
    }

    @Test
    @DisplayName("真实 PG：category 过滤在库侧生效")
    void shouldFilterByCategory() {
        store.upsertAll(MODEL, List.of(
                new KbVector(900_021L, DOC_A, 1, "MEDICAL", axis(4, 1f)),
                new KbVector(900_022L, DOC_B, 1, "PRODUCT", axis(4, 1f))));

        List<KbVectorHit> hits = store.search(
                new KbVectorQuery(axis(4, 1f), MODEL, List.of("PRODUCT"), 10));

        assertThat(hits).extracting(KbVectorHit::chunkId).containsExactly(900_022L);
    }

    @Test
    @DisplayName("真实 PG：按版本删除会保留复用的 chunkId")
    void shouldDeleteByDocVersionExcept() {
        // 先清空本文档：本类几个用例共用 DOC_A，JUnit 不保证方法顺序，
        // 不清场就会把「别的用例留下的行」也算进删除条数
        store.deleteByDoc(DOC_A);
        store.upsertAll(MODEL, List.of(
                new KbVector(900_031L, DOC_A, 1, "MEDICAL", axis(5, 1f)),
                new KbVector(900_032L, DOC_A, 1, "MEDICAL", axis(6, 1f)),
                new KbVector(900_033L, DOC_A, 1, "MEDICAL", axis(7, 1f))));

        assertThat(store.deleteByDocVersionExcept(DOC_A, 1, MODEL, List.of(900_031L, 900_033L))).isEqualTo(1);

        List<KbVectorHit> hits = store.search(
                new KbVectorQuery(axis(6, 1f), MODEL, List.of(), 100));
        assertThat(hits).extracting(KbVectorHit::chunkId).doesNotContain(900_032L);
        assertThat(store.deleteByDoc(DOC_A)).isGreaterThanOrEqualTo(2);
    }
}
