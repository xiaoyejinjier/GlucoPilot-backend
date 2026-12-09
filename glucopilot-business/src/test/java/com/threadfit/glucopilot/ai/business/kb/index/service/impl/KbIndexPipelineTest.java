package com.threadfit.glucopilot.ai.business.kb.index.service.impl;

import com.threadfit.glucopilot.ai.business.kb.chunk.SectionChunker;
import com.threadfit.glucopilot.ai.business.kb.embed.KbEmbeddingClient;
import com.threadfit.glucopilot.ai.business.kb.embed.KbEmbeddingException;
import com.threadfit.glucopilot.ai.business.kb.embed.EmbeddingFailure;
import com.threadfit.glucopilot.ai.business.kb.index.dto.KbIndexResult;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbChunk;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDocVersion;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbIndexTask;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbIndexTaskMapper;
import com.threadfit.glucopilot.ai.business.kb.index.support.KbDocumentSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserRegistry;
import com.threadfit.glucopilot.ai.business.kb.parse.markdown.MarkdownDocumentParser;
import com.threadfit.glucopilot.ai.business.kb.vector.InMemoryVectorStore;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVector;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import com.threadfit.glucopilot.common.mq.job.JobOutcome;
import com.threadfit.glucopilot.common.mybatis.MyBatisTestMappers;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 索引管道的十二条主路径（H2 真库 + 进程内向量库 + 假 embedding）。
 *
 * <h2>为什么用 H2 真库而不是 mock 掉三个 Mapper</h2>
 * 管道的正确性大半在两处 SQL 语义上：{@code claim} 的条件（PENDING 或租约过期）与
 * {@code selectPendingVectors} 的过滤（只取 PENDING）。mock 掉它们，测试就退化成"我调了它"，
 * 而真正的 bug（比如 claim 漏了租约过期、断点续算时把 READY 的块又算一遍）一个都测不出来。
 *
 * <h2>为什么 embedding 是假的</h2>
 * 向量内容不影响管道行为（只影响检索质量），而真调一次要花钱、要网络、还不可重复。
 * 假实现记录"被要求算哪些文本"，正好用来断言断点续算只算没算过的那几块。
 */
class KbIndexPipelineTest {

    private static final long DOC_ID = 7001L;

    private static final int DOC_VERSION = 1;

    private static final String MODEL = "text-embedding-v3";

    private JdbcTemplate jdbc;

    private KbIndexTaskMapper taskMapper;

    private KbDocVersionMapper versionMapper;

    private KbChunkMapper chunkMapper;

    private KbIndexWriter writer;

    private FakeDocumentSource documentSource;

    private FakeEmbeddingClient embeddingClient;

    private InMemoryVectorStore vectorStore;

    private KbIndexPipelineServiceImpl pipeline;

    private long taskId;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:kb_index_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        jdbc = new JdbcTemplate(ds);
        createSchema();
        taskMapper = MyBatisTestMappers.mapper(jdbc, KbIndexTaskMapper.class);
        versionMapper = MyBatisTestMappers.mapper(jdbc, KbDocVersionMapper.class);
        chunkMapper = MyBatisTestMappers.mapper(jdbc, KbChunkMapper.class);
        writer = new KbIndexWriter(chunkMapper, versionMapper);
        documentSource = new FakeDocumentSource(markdown());
        embeddingClient = new FakeEmbeddingClient();
        vectorStore = new InMemoryVectorStore();
        AiKbProperties properties = new AiKbProperties();
        properties.getIndex().setBatchSize(2);
        pipeline = new KbIndexPipelineServiceImpl(taskMapper, versionMapper, chunkMapper, writer,
                documentSource, new ParserRegistry(List.of(new MarkdownDocumentParser())),
                new SectionChunker(), embeddingClient, vectorStore, properties);

        jdbc.update("INSERT INTO kb_doc (id, doc_code, category, title) VALUES (?,?,?,?)",
                DOC_ID, "KB-DEMO", "MEDICAL", "糖尿病饮食指南");
        insertVersion("PUBLISHED", null, null, 1);
        taskId = insertTask(DOC_VERSION, 1);
    }

    @Test
    void indexesEverythingAndMarksReady() {
        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("SUCCESS", result.status(), result.message());
        assertEquals(JobOutcome.SUCCESS, result.outcome());
        assertTrue(result.chunkCount() > 0, "应当切出若干块");
        assertEquals(result.chunkCount(), result.readyCount(), "所有块都应有向量");

        KbIndexTask task = taskMapper.selectById(taskId);
        assertEquals("SUCCESS", task.getStatus());
        assertEquals(0, task.getAttempt(), "首次执行不消耗 attempt");
        assertNotNull(task.getFinishedAt());

        assertEquals(result.chunkCount(), vectorStore.size(), "PG 侧行数应等于块数");
        assertEquals(0, count("SELECT COUNT(*) FROM kb_chunk WHERE vector_state <> 'READY'"));
        KbDocVersion version = versionMapper.selectByDocAndVersion(DOC_ID, DOC_VERSION);
        assertEquals(result.chunkCount(), version.getChunkCount(), "版本行要回写块数");
        assertTrue(version.getTokenCount() > 0);
    }

    @Test
    void skipsWhenAnotherInstanceHoldsTheLease() {
        jdbc.update("UPDATE kb_index_task SET status = 'RUNNING', lease_owner = 'other', "
                + "lease_until = DATEADD('MINUTE', 10, CURRENT_TIMESTAMP) WHERE id = ?", taskId);

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("SKIPPED", result.status());
        assertEquals(JobOutcome.SUCCESS, result.outcome(), "被别人领走不是失败，不该进死信");
        assertEquals(0, embeddingClient.callCount, "不该白跑一次 embedding");
        assertEquals(0, count("SELECT COUNT(*) FROM kb_chunk"));
    }

    @Test
    void failsWithoutRetryWhenFormatUnsupported() {
        documentSource.bytes = "%PDF-1.4 fake".getBytes(StandardCharsets.US_ASCII);
        jdbc.update("UPDATE kb_doc_version SET file_type = 'doc' WHERE doc_id = ?", DOC_ID);

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("FAILED", result.status());
        assertEquals("PARSE_UNSUPPORTED", result.errorCode());
        assertFalse(result.retryable());
        assertEquals(JobOutcome.PERMANENT, result.outcome());
        KbIndexTask task = taskMapper.selectById(taskId);
        assertEquals("FAILED", task.getStatus(), "不可重试要直接落 FAILED，不能留在 PENDING");
        assertEquals(0, task.getAttempt(), "失败落终态时不该消耗 attempt");
    }

    @Test
    void retriesWhenEmbeddingIsRateLimited() {
        embeddingClient.failure = EmbeddingFailure.RATE_LIMIT;

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("FAILED", result.status());
        assertTrue(result.retryable());
        assertEquals(JobOutcome.RETRYABLE, result.outcome());
        KbIndexTask task = taskMapper.selectById(taskId);
        assertEquals("PENDING", task.getStatus(), "可重试要回到 PENDING 等重投");
        assertEquals(1, task.getAttempt());
        assertEquals(0, vectorStore.size());
    }

    @Test
    void resumesOnlyUnreadyChunksAfterCrash() {
        // 模拟"上次算到一半崩了"：三块，两块已经 READY，一块还 PENDING
        pipeline.run(taskId, "event");
        jdbc.update("UPDATE kb_index_task SET status = 'PENDING', lease_owner = NULL, lease_until = NULL, "
                + "finished_at = NULL WHERE id = ?", taskId);
        List<Long> ids = jdbc.queryForList("SELECT id FROM kb_chunk ORDER BY chunk_index", Long.class);
        assertTrue(ids.size() >= 2, "这个夹具至少要切出两块");
        jdbc.update("UPDATE kb_chunk SET vector_state = 'PENDING', embed_model = NULL WHERE id = ?", ids.get(0));
        embeddingClient.reset();

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("SUCCESS", result.status());
        assertEquals(1, embeddingClient.callCount, "只该为那一块补算一次");
        assertEquals(1, embeddingClient.texts.size());
        assertEquals(0, count("SELECT COUNT(*) FROM kb_chunk WHERE vector_state <> 'READY'"));
    }

    @Test
    void rerunKeepsChunkIdentityAndCostsNoEmbedding() {
        pipeline.run(taskId, "event");
        List<Long> before = jdbc.queryForList("SELECT id FROM kb_chunk ORDER BY chunk_index", Long.class);
        int vectorsBefore = vectorStore.size();
        jdbc.update("UPDATE kb_index_task SET status = 'PENDING', lease_owner = NULL, lease_until = NULL, "
                + "finished_at = NULL WHERE id = ?", taskId);
        embeddingClient.reset();

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("SUCCESS", result.status());
        assertEquals(before, jdbc.queryForList("SELECT id FROM kb_chunk ORDER BY chunk_index", Long.class),
                "正文没变 ⇒ 块 id 必须原地保留（引用不断链）");
        assertEquals(0, embeddingClient.callCount, "内容哈希命中就该跳过向量化");
        assertEquals(vectorsBefore, vectorStore.size());
    }

    @Test
    void cleansOrphanVectorsLeftByShrinkingRechunk() {
        pipeline.run(taskId, "event");
        int realVectors = vectorStore.size();
        assertTrue(realVectors > 0, "这个夹具至少要切出一块");

        // 模拟"上一版块更多"：本版本里塞一条已不存在的块的向量（重切变短后就是这样残留的）
        vectorStore.upsertAll(MODEL, List.of(new KbVector(999_001L, DOC_ID, DOC_VERSION, "MEDICAL",
                new float[] {1f, 0f, 0f, 0f})));
        assertEquals(realVectors + 1, vectorStore.size());

        jdbc.update("UPDATE kb_index_task SET status = 'PENDING', lease_owner = NULL, lease_until = NULL, "
                + "finished_at = NULL WHERE id = ?", taskId);

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("SUCCESS", result.status(), result.message());
        assertEquals(realVectors, vectorStore.size(), "没有对应正文的向量必须被清掉");
    }

    @Test
    void cancellingOneVersionDoesNotWipeAnotherVersionsVectors() {
        // v1 索引完成，留下它的向量
        pipeline.run(taskId, "event");
        int v1Vectors = vectorStore.size();
        assertTrue(v1Vectors > 0, "这个夹具至少要切出一块");
        int v1Chunks = count("SELECT COUNT(*) FROM kb_chunk WHERE doc_version = 1");

        // v2：同样 PUBLISHED、任务与版本对得上，能进到向量化阶段
        jdbc.update("INSERT INTO kb_doc_version (id, doc_id, doc_version, source_type, storage_key, file_type, "
                        + "content_hash, review_state, parsed_revision) VALUES (?,?,?,?,?,?,?,?,?)",
                2L, DOC_ID, 2, "UPLOAD", "kb/demo-v2.md", "md", "hash-2", "PUBLISHED", 1);
        jdbc.update("INSERT INTO kb_index_task (id, doc_id, doc_version, parsed_revision, task_type, status, "
                        + "attempt, max_attempt) VALUES (?,?,?,?,?,?,?,?)",
                9002L, DOC_ID, 2, 1, "INDEX", "PENDING", 0, 3);

        // 算向量的那一刻把 v2 下架：触发批次回查取消 + 清场
        embeddingClient.onCall = () -> jdbc.update(
                "UPDATE kb_doc_version SET review_state = 'ARCHIVED' WHERE doc_id = ? AND doc_version = 2", DOC_ID);

        KbIndexResult result = pipeline.run(9002L, "event");

        assertEquals("CANCELLED", result.status(), result.message());
        assertEquals(v1Vectors, vectorStore.size(), "取消 v2 不能把 v1 的向量一起清掉（按文档删就是旧 bug）");
        assertEquals(v1Chunks, count("SELECT COUNT(*) FROM kb_chunk WHERE doc_version = 1"), "v1 的块也不能被清掉");
    }

    @Test
    void cancelsWhenParsedRevisionChanged() {
        jdbc.update("UPDATE kb_index_task SET parsed_revision = 1 WHERE id = ?", taskId);
        jdbc.update("UPDATE kb_doc_version SET parsed_revision = 2 WHERE doc_id = ?", DOC_ID);

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("CANCELLED", result.status());
        assertEquals(JobOutcome.SUCCESS, result.outcome(), "取消不是失败，不该重投");
        assertEquals(0, embeddingClient.callCount);
        assertEquals(0, count("SELECT COUNT(*) FROM kb_chunk"));
    }

    @Test
    void cancelsWhenVersionIsNotPublished() {
        jdbc.update("UPDATE kb_doc_version SET review_state = 'DRAFT' WHERE doc_id = ?", DOC_ID);

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("CANCELLED", result.status());
        assertEquals(0, embeddingClient.callCount);
    }

    @Test
    void indexesDespiteSubSecondClockSkewOnEffectiveFrom() {
        // 回归（2026-12-07 真库事故）：发布写的是 NOW(3)（毫秒），而 selectDbNow() 的
        // CURRENT_TIMESTAMP 在 DATETIME(0) 上被截断到秒；同一秒内比较会把"刚发布"误判成
        // "还没到生效时间"，任务被置 CANCELLED（终态、不会重试），文档从此没有向量。
        jdbc.update("UPDATE kb_doc_version SET effective_from = DATEADD('MILLISECOND', 400, CURRENT_TIMESTAMP) "
                + "WHERE doc_id = ?", DOC_ID);

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("SUCCESS", result.status(), result.message());
        assertTrue(result.readyCount() > 0, "几百毫秒的时钟截断不该阻止索引");
        assertEquals(0, count("SELECT COUNT(*) FROM kb_chunk WHERE vector_state <> 'READY'"));
    }

    @Test
    void cancelsWhenEffectiveWindowHasPassed() {
        jdbc.update("UPDATE kb_doc_version SET effective_to = DATEADD('DAY', -1, CURRENT_TIMESTAMP) "
                + "WHERE doc_id = ?", DOC_ID);

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("CANCELLED", result.status());
        assertEquals(0, count("SELECT COUNT(*) FROM kb_chunk"), "过期版本连块都不该落");
    }

    @Test
    void cancelsAndClearsVectorsWhenUnpublishedDuringEmbedding() {
        // 第一批发向量时把文档下架：模拟"运营在我们的窗口里点了下线"
        embeddingClient.onCall = () -> jdbc.update(
                "UPDATE kb_doc_version SET review_state = 'ARCHIVED' WHERE doc_id = ?", DOC_ID);

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("CANCELLED", result.status(), result.message());
        assertEquals(0, vectorStore.size(), "已下架就不能留下任何向量（否则下架内容仍可检索）");
        assertEquals("CANCELLED", taskMapper.selectById(taskId).getStatus());
    }

    @Test
    void failsWithRetryWhenVectorStoreIsDown() {
        KbIndexPipelineServiceImpl broken = new KbIndexPipelineServiceImpl(taskMapper, versionMapper,
                chunkMapper, writer, documentSource, new ParserRegistry(List.of(new MarkdownDocumentParser())),
                new SectionChunker(), embeddingClient, new FailingVectorStore(), properties());

        KbIndexResult result = broken.run(taskId, "event");

        assertEquals("FAILED", result.status());
        assertEquals("PG_WRITE_FAILED", result.errorCode());
        assertEquals(JobOutcome.RETRYABLE, result.outcome());
        assertEquals("PENDING", taskMapper.selectById(taskId).getStatus());
        assertEquals(0, count("SELECT COUNT(*) FROM kb_chunk WHERE vector_state = 'READY'"),
                "PG 没写成功就不能把块标成 READY");
    }

    /**
     * 空文档：解析层先拦下（{@code PARSE_EMPTY}），根本走不到切分。
     *
     * <p>管道的 {@code CHUNK_EMPTY} 则是<b>兜底</b>：解析器认为有内容、但切分后一块都留不下
     * （例如整篇只有图片/表格说明被丢弃）。两条闸门都有必要——它们挡的是不同层级的空。</p>
     */
    @Test
    void failsWhenParseFindsNoContent() {
        documentSource.bytes = "\n\n\n".getBytes(StandardCharsets.UTF_8);

        KbIndexResult result = pipeline.run(taskId, "event");

        assertEquals("FAILED", result.status());
        assertEquals("PARSE_EMPTY", result.errorCode());
        assertFalse(result.retryable());
        assertEquals(JobOutcome.PERMANENT, result.outcome());
    }

    // ---------- 夹具 ----------

    private AiKbProperties properties() {
        AiKbProperties properties = new AiKbProperties();
        properties.getIndex().setBatchSize(2);
        return properties;
    }

    private void createSchema() throws Exception {
        List<String> ddl = List.of(
                "CREATE TABLE kb_doc (id BIGINT PRIMARY KEY, doc_code VARCHAR(64), category VARCHAR(16), "
                        + "title VARCHAR(200), risk_level VARCHAR(8), priority INT, remark VARCHAR(500))",
                "CREATE TABLE kb_doc_version (id BIGINT PRIMARY KEY, doc_id BIGINT, doc_version INT, "
                        + "source_type VARCHAR(16), storage_key VARCHAR(255), file_type VARCHAR(16), "
                        + "content_hash VARCHAR(64), chunk_count INT, token_count INT, review_state VARCHAR(16), "
                        + "effective_from TIMESTAMP, effective_to TIMESTAMP, parsed_revision INT, "
                        + "gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
                "CREATE TABLE kb_chunk (id BIGINT AUTO_INCREMENT PRIMARY KEY, doc_id BIGINT, doc_version INT, "
                        + "chunk_index INT, heading_path VARCHAR(512), content CLOB, content_hash VARCHAR(64), "
                        + "token_estimate INT, edited INT DEFAULT 0, char_count INT, strategy VARCHAR(16), "
                        + "block_from INT, block_to INT, page_from INT, page_to INT, "
                        + "chunk_state VARCHAR(16) DEFAULT 'ACTIVE', vector_state VARCHAR(16) DEFAULT 'PENDING', "
                        + "embed_model VARCHAR(64), gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                        + "gmt_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
                "CREATE TABLE kb_index_task (id BIGINT PRIMARY KEY, doc_id BIGINT, doc_version INT, "
                        + "parsed_revision INT, task_type VARCHAR(16), status VARCHAR(16), attempt INT DEFAULT 0, "
                        + "max_attempt INT DEFAULT 3, error_code VARCHAR(64), error_msg VARCHAR(500), "
                        + "lease_owner VARCHAR(64), lease_until TIMESTAMP, started_at TIMESTAMP, "
                        + "finished_at TIMESTAMP, created_by BIGINT, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                        + "gmt_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        for (String statement : ddl) {
            jdbc.execute(statement);
        }
    }

    private void insertVersion(String state, java.time.LocalDateTime from, java.time.LocalDateTime to,
                              Integer parsedRevision) {
        jdbc.update("INSERT INTO kb_doc_version (id, doc_id, doc_version, source_type, storage_key, file_type, "
                        + "content_hash, review_state, effective_from, effective_to, parsed_revision) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                1L, DOC_ID, DOC_VERSION, "UPLOAD", "kb/demo.md", "md", "hash-" + DOC_VERSION,
                state, from, to, parsedRevision);
    }

    private long insertTask(int docVersion, Integer parsedRevision) {
        jdbc.update("INSERT INTO kb_index_task (id, doc_id, doc_version, parsed_revision, task_type, status, "
                        + "attempt, max_attempt) VALUES (?,?,?,?,?,?,?,?)",
                9001L, DOC_ID, docVersion, parsedRevision, "INDEX", "PENDING", 0, 3);
        return 9001L;
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    /** 足够切出多块、并带两级标题的正文（切片器按节聚合，标题会被前置进 chunk）。 */
    private static String markdown() {
        StringBuilder text = new StringBuilder("# 糖尿病饮食指南\n\n## 一、总则\n\n");
        for (int i = 0; i < 12; i++) {
            text.append("糖尿病患者应保持规律进餐，主食定量并与蛋白质搭配，避免精制糖。第")
                    .append(i + 1).append("条说明。\n\n");
        }
        text.append("## 二、水果\n\n血糖控制平稳时可少量食用低升糖指数水果，如柚子、苹果。\n");
        return text.toString();
    }

    /** 原文口：测试直接用内存字节，不连 MinIO。 */
    private static final class FakeDocumentSource implements KbDocumentSource {

        private byte[] bytes;

        FakeDocumentSource(String text) {
            this.bytes = text.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public byte[] load(KbDocVersion version) {
            return bytes;
        }
    }

    /** 假 embedding：记录"被要求算哪几段文本"，可注入失败或副作用。 */
    private static final class FakeEmbeddingClient implements KbEmbeddingClient {

        private final List<String> texts = new ArrayList<>();

        private int callCount;

        private EmbeddingFailure failure;

        private Runnable onCall;

        @Override
        public float[] embed(String text) {
            return embedAll(List.of(text)).get(0);
        }

        @Override
        public List<float[]> embedAll(List<String> batch) {
            callCount++;
            texts.addAll(batch);
            if (onCall != null) {
                onCall.run();
            }
            if (failure != null) {
                throw new KbEmbeddingException(failure, "假失败：" + failure);
            }
            List<float[]> vectors = new ArrayList<>(batch.size());
            for (String ignored : batch) {
                vectors.add(new float[] {1f, 0f, 0f, 0f});
            }
            return vectors;
        }

        @Override
        public String model() {
            return MODEL;
        }

        @Override
        public int dim() {
            return 4;
        }

        @Override
        public boolean available() {
            return true;
        }

        void reset() {
            texts.clear();
            callCount = 0;
        }
    }

    /** PG 不可用：upsert 直接抛连接异常。 */
    private static final class FailingVectorStore extends InMemoryVectorStore {

        @Override
        public void upsertAll(String embedModel, List<KbVector> rows) {
            throw new IllegalStateException("Connection refused: postgresql://192.168.100.3:1188");
        }
    }
}
