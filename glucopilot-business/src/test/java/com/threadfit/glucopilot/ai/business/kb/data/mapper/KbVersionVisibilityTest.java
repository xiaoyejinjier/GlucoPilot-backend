package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import com.threadfit.glucopilot.common.mybatis.MyBatisTestMappers;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 检索侧「可见版本」的两条约束：**一个文档只认一个版本**、**该版本必须整篇就绪**。
 *
 * <p>这两条是"上传新版本不打断检索"的全部机制：
 * <ul>
 *   <li>新版本索引期间不满足"无 PENDING 块"，所以 {@code selectVisible} 继续返回旧版本；</li>
 *   <li>最后一块置 READY 之后，新版本满足条件且版本号更大，下一次查询自然切过去；</li>
 *   <li>不需要任何"切换事务"，也不存在"新旧两代块混排"。</li>
 * </ul>
 *
 * <p>用真实 H2 + 真实 Mapper：这段逻辑全在 SQL 里，mock 掉就什么都没验到。
 */
class KbVersionVisibilityTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 9, 17, 30);

    private JdbcTemplate jdbc;
    private KbDocVersionMapper mapper;
    private long docId;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:kb_vis_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE kb_doc (id BIGINT PRIMARY KEY, category VARCHAR(16), title VARCHAR(200), "
                + "audience VARCHAR(16), is_deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE kb_doc_version (id BIGINT PRIMARY KEY, doc_id BIGINT, doc_version INT, "
                + "review_state VARCHAR(16), effective_from TIMESTAMP NULL, effective_to TIMESTAMP NULL, "
                + "app_version_label VARCHAR(64))");
        jdbc.execute("CREATE TABLE kb_chunk (id BIGINT PRIMARY KEY, doc_id BIGINT, doc_version INT, "
                + "chunk_state VARCHAR(16), vector_state VARCHAR(16))");
        mapper = MyBatisTestMappers.mapper(jdbc, KbDocVersionMapper.class);

        docId = 10L;
        jdbc.update("INSERT INTO kb_doc (id, category, title, audience, is_deleted) VALUES (?,?,?,?,0)",
                docId, "MEDICAL", "二甲双胍用药说明", "BOTH");
    }

    @Test
    void 新版本还在索引时继续用旧版本() {
        version(1, "PUBLISHED");
        chunks(1, "READY", "READY");
        version(2, "PUBLISHED");
        chunks(2, "READY", "PENDING");

        List<KbVisibleVersionRow> rows = mapper.selectVisible(List.of(docId), NOW);

        assertEquals(1, rows.size(), "同一文档只应返回一个版本");
        assertEquals(1, rows.get(0).getDocVersion(), "新版本未就绪时必须回退到旧版本");
    }

    @Test
    void 新版本全就绪后立刻接管() {
        version(1, "PUBLISHED");
        chunks(1, "READY");
        version(2, "PUBLISHED");
        chunks(2, "READY", "READY");

        List<KbVisibleVersionRow> rows = mapper.selectVisible(List.of(docId), NOW);

        assertEquals(1, rows.size());
        assertEquals(2, rows.get(0).getDocVersion());
        assertEquals("MEDICAL", rows.get(0).getCategory());
    }

    @Test
    void 两代都就绪时只取版本号大的() {
        version(1, "PUBLISHED");
        chunks(1, "READY");
        version(2, "PUBLISHED");
        chunks(2, "READY");

        List<KbVisibleVersionRow> rows = mapper.selectVisible(List.of(docId), NOW);

        assertEquals(1, rows.size(), "两代并存是退役前的短暂状态，检索也只能看到一代");
        assertEquals(2, rows.get(0).getDocVersion());
    }

    @Test
    void 没有块的发布版本仍算可见() {
        version(1, "PUBLISHED");
        chunks(1, "READY");
        version(2, "PUBLISHED"); // 发布了、还没开始切块

        List<KbVisibleVersionRow> rows = mapper.selectVisible(List.of(docId), NOW);

        // 零块不阻塞可见性：它召回为空，但也谈不上"半发布"；真正要挡的是"块在写、还没写完"（PENDING）。
        // 挡得太狠会出现另一种空窗：发布那一刻新版本就不可见、旧版本又被挤掉。
        assertEquals(2, rows.get(0).getDocVersion());
    }

    @Test
    void 只有PENDING块才算未就绪() {
        version(1, "PUBLISHED");
        chunks(1, "READY");
        version(2, "PUBLISHED");
        chunks(2, "FAILED", "READY");

        List<KbVisibleVersionRow> rows = mapper.selectVisible(List.of(docId), NOW);

        // FAILED 是"落定但失败"，不是"还在跑"。判据只挡 PENDING：
        // 词法召回复用同一批块，嵌入失败的块照样能被检索到，整篇不该因为个别块失败而消失。
        assertEquals(2, rows.get(0).getDocVersion(), "FAILED 属于已落定，不阻塞版本接管");
    }

    @Test
    void 受众与有效期仍然生效() {
        jdbc.update("UPDATE kb_doc SET audience = 'DOCTOR' WHERE id = ?", docId);
        version(1, "PUBLISHED");
        chunks(1, "READY");

        assertTrue(mapper.selectVisible(List.of(docId), NOW).isEmpty(), "医生专用文档不进用户检索池");
        assertEquals(1, mapper.selectVisibleForAudience(List.of(docId), NOW, List.of("DOCTOR", "BOTH")).size());

        jdbc.update("UPDATE kb_doc SET audience = 'BOTH' WHERE id = ?", docId);
        jdbc.update("UPDATE kb_doc_version SET effective_to = ? WHERE doc_id = ? AND doc_version = 1",
                NOW.minusDays(1), docId);
        assertTrue(mapper.selectVisible(List.of(docId), NOW).isEmpty(), "过了有效期终点不可检索");
    }

    @Test
    void 下架整篇后不可检索且不回滚() {
        version(1, "PUBLISHED");
        chunks(1, "READY");
        version(2, "PUBLISHED");
        chunks(2, "READY");

        // ① 索引完成时退役旧版本：此后只有新版本可检索
        assertEquals(1, mapper.archiveOlderPublished(docId, 2, NOW));
        assertNotNull(effectiveTo(1), "退役要把有效期终点钉住");
        assertEquals(2, mapper.selectVisible(List.of(docId), NOW).get(0).getDocVersion());

        // ② 下架＝整篇下线：所有 PUBLISHED 版本一起归档，**不回滚**任何旧版本
        assertEquals(List.of(2), mapper.selectPublishedVersions(docId));
        assertEquals(1, mapper.archiveAllPublished(docId, NOW));

        assertTrue(mapper.selectVisible(List.of(docId), NOW).isEmpty(), "整篇下线后不该有任何版本可检索");
        assertEquals("ARCHIVED", state(1), "旧版本保持归档，不会被顶回来");
        assertEquals("ARCHIVED", state(2));
        assertTrue(mapper.selectPublishedVersions(docId).isEmpty());
    }

    // ────────────────────────────── 造数 ──────────────────────────────

    private void version(int docVersion, String reviewState) {
        jdbc.update("INSERT INTO kb_doc_version (id, doc_id, doc_version, review_state, effective_from, "
                        + "effective_to, app_version_label) VALUES (?,?,?,?,?,NULL,?)",
                versionId(docVersion), docId, docVersion, reviewState, NOW.minusDays(1), null);
    }

    private long versionId(int docVersion) {
        return (long) (docId * 100 + docVersion);
    }

    /** 变长参数按 `(chunkIndex, vectorState)` 成对传入。 */
    private void chunks(int docVersion, String... states) {
        for (int i = 0; i < states.length; i++) {
            jdbc.update("INSERT INTO kb_chunk (id, doc_id, doc_version, chunk_state, vector_state) VALUES (?,?,?,?,?)",
                    (long) (docId * 10_000 + docVersion * 100 + i), docId, docVersion, "ACTIVE", states[i]);
        }
    }

    private String state(int docVersion) {
        return jdbc.queryForObject("SELECT review_state FROM kb_doc_version WHERE doc_id = ? AND doc_version = ?",
                String.class, docId, docVersion);
    }

    private LocalDateTime effectiveTo(int docVersion) {
        return jdbc.queryForObject("SELECT effective_to FROM kb_doc_version WHERE doc_id = ? AND doc_version = ?",
                LocalDateTime.class, docId, docVersion);
    }
}
