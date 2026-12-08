package com.threadfit.glucopilot.ai.business.kb.doc.service.impl;

import com.threadfit.glucopilot.ai.business.kb.chunk.SectionChunker;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDocVersion;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbIndexTaskMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbMedicalTermMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbVisibleVersionRow;
import com.threadfit.glucopilot.ai.business.kb.doc.dto.KbDocDtos;
import com.threadfit.glucopilot.ai.business.kb.doc.service.KbDocumentService;
import com.threadfit.glucopilot.ai.business.kb.doc.support.BlockEditValidator;
import com.threadfit.glucopilot.ai.business.kb.doc.support.KbBlockCodec;
import com.threadfit.glucopilot.ai.business.kb.doc.support.KbReviewerGuard;
import com.threadfit.glucopilot.ai.business.kb.doc.support.MedicalTextGuard;
import com.threadfit.glucopilot.ai.business.kb.index.dto.KbIndexTaskView;
import com.threadfit.glucopilot.ai.business.kb.index.mq.KbIndexJobs;
import com.threadfit.glucopilot.ai.business.kb.index.service.impl.KbIndexTaskServiceImpl;
import com.threadfit.glucopilot.ai.business.kb.index.support.KbDocumentSource;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import com.threadfit.glucopilot.ai.business.kb.parse.DocumentParser;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserRegistry;
import com.threadfit.glucopilot.ai.business.kb.parse.markdown.MarkdownDocumentParser;
import com.threadfit.glucopilot.ai.business.kb.parse.txt.TxtDocumentParser;
import com.threadfit.glucopilot.ai.business.kb.vector.InMemoryVectorStore;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVectorStore;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.audit.OpsAuditRecorder;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.mybatis.MyBatisTestMappers;
import com.threadfit.glucopilot.file.storage.ObjectStorageService;
import com.threadfit.glucopilot.file.vo.FileVos;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理端最小闭环的状态机（H2 真库 + 真解析/真切片 + 假对象存储）。
 *
 * <h2>为什么用 H2 真库</h2>
 * 闭环的正确性大半在几条条件 UPDATE 上：{@code markSubmitted} 只能从 DRAFT 出发、
 * {@code updateBlocks} 要拿 {@code parsed_revision} 做乐观锁、{@code markPublished} 只能从 IN_REVIEW 出发。
 * 把 Mapper mock 掉，这些"抢不到就 409"的语义一条都测不出来。
 *
 * <h2>为什么对象存储是假的</h2>
 * 上传是"预签名直传"的两步流程，测试里没有 MinIO 也没有必要有：闭环的输入是
 * "对象已存在 + 能读回字节"，所以只要桩住 {@code objectExists/objectSize/openObject} 三个方法。
 */
class KbDocumentFlowTest {

    private static final long OPS_ID = 3001L;

    private static final long DOCTOR_ID = 3002L;

    private static final String STORAGE_KEY = "kb/2026/12/demo.md";

    private JdbcTemplate jdbc;

    private KbDocVersionMapper versionMapper;

    private ObjectStorageService storage;

    private KbIndexJobs indexJobs;

    private KbDocumentServiceImpl service;

    private OpsAuditRecorder audit;

    private KbIndexTaskMapper taskMapper;

    private KbIndexTaskServiceImpl indexTaskService;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:kb_doc_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        jdbc = new JdbcTemplate(ds);
        createSchema();

        KbDocMapper docMapper = MyBatisTestMappers.mapper(jdbc, KbDocMapper.class);
        versionMapper = MyBatisTestMappers.mapper(jdbc, KbDocVersionMapper.class);
        KbIndexTaskMapper taskMapper = MyBatisTestMappers.mapper(jdbc, KbIndexTaskMapper.class);
        this.taskMapper = taskMapper;
        KbMedicalTermMapper termMapper = MyBatisTestMappers.mapper(jdbc, KbMedicalTermMapper.class);
        seedTerms();

        storage = mock(ObjectStorageService.class);
        indexJobs = mock(KbIndexJobs.class);
        audit = mock(OpsAuditRecorder.class);

        byte[] bytes = markdown().getBytes(StandardCharsets.UTF_8);
        when(storage.objectExists(anyString())).thenReturn(true);
        when(storage.objectSize(anyString())).thenReturn((long) bytes.length);
        when(storage.openObject(anyString(), anyLong(), anyLong()))
                .thenAnswer(invocation -> new ByteArrayInputStream(bytes));
        when(storage.createUploadCredential(any(), anyString(), anyLong(), anyLong()))
                .thenReturn(FileVos.UploadCredential.builder()
                        .uploadUrl("http://upload.test/" + STORAGE_KEY)
                        .storageKey(STORAGE_KEY)
                        .expireIn(900L)
                        .build());

        List<DocumentParser> parsers = List.of(new MarkdownDocumentParser(), new TxtDocumentParser());
        service = new KbDocumentServiceImpl(docMapper, versionMapper, taskMapper, termMapper,
                new ParserRegistry(parsers), new KbBlockCodec(),
                new BlockEditValidator(new MedicalTextGuard()), new SectionChunker(),
                new FakeDocumentSource(bytes), storage,
                new StaticListableBeanFactory(java.util.Map.of("kbVectorStore", new InMemoryVectorStore()))
                        .getBeanProvider(KbVectorStore.class), indexJobs, audit,
                new KbReviewerGuard(jdbc));

        // 索引任务运营面：与管道分开装配，复用的只有 mappers 与派发口
        indexTaskService = new KbIndexTaskServiceImpl(docMapper, versionMapper, taskMapper, indexJobs,
                new AiKbProperties(), audit);
    }

    @Test
    void fullPathParsesEditsSubmitsReviewsAndPublishes() {
        long docId = service.create(new KbDocDtos.DocumentForm("DM-DRUG-001", "MEDICAL", "糖尿病用药说明",
                "L1", null, 10, "首版"), OPS_ID);

        KbDocDtos.UploadCredentialVo credential =
                service.uploadCredential(docId, "demo.md", 512, OPS_ID);
        assertEquals(STORAGE_KEY, credential.storageKey());

        KbDocDtos.VersionRow version = service.createVersion(docId,
                new KbDocDtos.VersionForm(STORAGE_KEY, "demo.md", "v1.0"), OPS_ID);
        assertEquals(1, version.docVersion());
        assertEquals("DRAFT", version.reviewState());

        KbDocDtos.PreviewVo preview = service.parse(docId, 1, OPS_ID);
        assertTrue(preview.blocks().size() >= 3);
        assertEquals(1, preview.revision());
        // 标题块与正文块要分得开：Markdown 的 # 与 ## 都进了 outline
        assertTrue(preview.outline().size() >= 2);

        KbDocDtos.EditResult edit = service.editBlocks(docId, 1, new KbDocDtos.EditForm(
                preview.revision(),
                List.of(new KbDocDtos.BlockOp("UPDATE_TEXT", 1, "格列美脲 2mg，每日一次，早餐前服。", null, null)),
                "修正标点", false), OPS_ID);
        assertEquals(2, edit.revision());
        assertEquals(1, edit.changed());
        assertFalse(edit.autoDemoted());

        KbDocDtos.ChunkPreviewVo chunks = service.chunkPreview(docId, 1, 20);
        assertTrue(chunks.total() >= 1);
        assertTrue(chunks.totalTokens() > 0);

        assertEquals("IN_REVIEW", service.submit(docId, 1, OPS_ID).reviewState());

        KbDocDtos.VersionRow published = service.review(docId, 1,
                new KbDocDtos.ReviewForm(true, "内容无误"), DOCTOR_ID);
        assertEquals("PUBLISHED", published.reviewState());

        // 发布即落索引任务，并把任务投给 MQ（这条是"闭环接上管道"的唯一证据）
        Integer tasks = jdbc.queryForObject(
                "SELECT COUNT(*) FROM kb_index_task WHERE doc_id = ? AND doc_version = 1 AND status = 'PENDING'",
                Integer.class, docId);
        assertEquals(1, tasks);
        verify(indexJobs).publish(anyLong(), eq(docId), eq(1), eq("publish"));
    }

    @Test
    void doctorOnlyDocumentIsInvisibleToUserRetrieval() {
        // 同一份 markdown 落成三篇：给用户 / 给医生 / 两边都用
        long userDoc = publishedWithAudience("DM-USER-001", "USER");
        long doctorDoc = publishedWithAudience("DM-DOC-001", "DOCTOR");
        long bothDoc = publishedWithAudience("DM-BOTH-001", "BOTH");

        List<Long> visible = versionMapper
                .selectVisible(List.of(userDoc, doctorDoc, bothDoc), LocalDateTime.now())
                .stream().map(row -> row.getDocId()).toList();

        assertTrue(visible.contains(userDoc), "USER 文档必须能被用户对话检索到");
        assertTrue(visible.contains(bothDoc), "BOTH 两边都用，用户侧也应当可见");
        assertFalse(visible.contains(doctorDoc),
                "面向医生的原文一旦进用户检索池，模型会把「A 级证据」原样引用给患者");
    }

    @Test
    void changingAudienceFlipsUserVisibilityImmediately() {
        long docId = publishedWithAudience("DM-SWITCH-001", "USER");
        assertTrue(userSees(docId), "初始是 USER，用户侧应当能检索到");

        KbDocDtos.DocRow row = service.changeAudience(docId,
                new KbDocDtos.AudienceForm("DOCTOR", "这份只给医生看"), OPS_ID);
        assertEquals("DOCTOR", row.audience());
        assertFalse(userSees(docId),
                "改受众立即生效：受众不进向量库，过滤在检索回源的 SQL 上，不需要重跑索引");
        verify(audit).record(eq("kb"), eq("kb_doc_audience"), anyString(), eq("kb_doc"), eq(docId),
                argThat(detail -> detail != null && detail.contains("\"after\":\"DOCTOR\"")));

        service.changeAudience(docId, new KbDocDtos.AudienceForm("BOTH", "患者也需要这段内容"), OPS_ID);
        assertTrue(userSees(docId), "改成 BOTH 后用户侧重新可见");
    }

    @Test
    void audienceChangeRejectsBadValueAndShortReason() {
        long docId = publishedWithAudience("DM-SWITCH-002", "USER");

        BizException badValue = assertThrows(BizException.class, () -> service.changeAudience(docId,
                new KbDocDtos.AudienceForm("PATIENT", "想给患者看"), OPS_ID));
        assertEquals(ErrorCode.BAD_REQUEST, badValue.getErrorCode());

        BizException shortReason = assertThrows(BizException.class, () -> service.changeAudience(docId,
                new KbDocDtos.AudienceForm("DOCTOR", "改"), OPS_ID));
        assertEquals(ErrorCode.UNPROCESSABLE, shortReason.getErrorCode());

        // 校验没过就不该写库、也不该留痕（否则审计里会出现一条"改成功了"的假记录）
        assertEquals("USER", service.detail(docId).doc().audience());
        verify(audit, never()).record(eq("kb"), eq("kb_doc_audience"), any(), any(), any(), any());
    }

    @Test
    void listFiltersByAudience() {
        long userDoc = publishedWithAudience("DM-FILTER-U", "USER");
        long doctorDoc = publishedWithAudience("DM-FILTER-D", "DOCTOR");

        List<Long> doctorOnly = service.list(null, null, null, "DOCTOR", null, 1, 20).records()
                .stream().map(KbDocDtos.DocRow::id).toList();
        assertTrue(doctorOnly.contains(doctorDoc));
        assertFalse(doctorOnly.contains(userDoc), "按受众筛选要真的生效，否则运营会以为库里没有");

        BizException error = assertThrows(BizException.class,
                () -> service.list(null, null, null, "PATIENT", null, 1, 20));
        assertEquals(ErrorCode.BAD_REQUEST, error.getErrorCode(),
                "非法受众值应当直接拒绝，而不是返回空列表");
    }

    @Test
    void audienceScopedRetrievalIsComplementary() {
        long userDoc = publishedWithAudience("DM-SCOPE-U", "USER");
        long doctorDoc = publishedWithAudience("DM-SCOPE-D", "DOCTOR");
        long bothDoc = publishedWithAudience("DM-SCOPE-B", "BOTH");
        List<Long> ids = List.of(userDoc, doctorDoc, bothDoc);

        List<Long> doctorSide = versionMapper
                .selectVisibleForAudience(ids, LocalDateTime.now(), List.of("DOCTOR", "BOTH"))
                .stream().map(row -> row.getDocId()).toList();
        List<Long> userSide = versionMapper.selectVisible(ids, LocalDateTime.now())
                .stream().map(row -> row.getDocId()).toList();

        assertTrue(doctorSide.contains(doctorDoc), "医生侧必须能查到专门给医生的库 B 文档");
        assertTrue(doctorSide.contains(bothDoc));
        assertFalse(doctorSide.contains(userDoc), "医生侧不该被纯用户文档淹没：那条是给患者看的加工稿");
        assertFalse(userSide.contains(doctorDoc), "用户侧仍然查不到库 B——两侧受众互补，不重叠");
    }
    @Test
    void reviewerCannotApproveOwnSubmission() {        long docId = draftWithParsedVersion();

        service.submit(docId, 1, OPS_ID);
        BizException error = assertThrows(BizException.class,
                () -> service.review(docId, 1, new KbDocDtos.ReviewForm(true, null), OPS_ID));
        assertEquals(ErrorCode.FORBIDDEN, error.getErrorCode());
        verify(indexJobs, never()).publish(anyLong(), any(), any(), anyString());
    }

    @Test
    void reviewerMustBeApprovedDoctor() {
        long docId = draftWithParsedVersion();
        service.submit(docId, 1, OPS_ID);

        // 换一个"不是提交人、但也不是医生"的账号：权限点可能有，资格没有
        BizException error = assertThrows(BizException.class, () -> service.review(docId, 1,
                new KbDocDtos.ReviewForm(true, null), 4999L));
        assertEquals(ErrorCode.FORBIDDEN, error.getErrorCode());
        assertTrue(error.getMessage().contains("医生"), "报错要说清是「不是医生」而不是「没权限」");
        verify(indexJobs, never()).publish(anyLong(), any(), any(), anyString());
    }

    @Test
    void pendingQueueExcludesOwnSubmissions() {
        long docId = draftWithParsedVersion();
        service.submit(docId, 1, OPS_ID);

        // 运营自己看队列：看不见自己提交的
        assertTrue(service.pendingReviews(OPS_ID, 1, 20).records().isEmpty());
        // 医生看队列：看得见，且带上文档编码与提交人昵称
        KbDocumentService.ReviewQueue queue = service.pendingReviews(DOCTOR_ID, 1, 20);
        assertEquals(1L, queue.total());
        assertEquals(OPS_ID, queue.records().get(0).getSubmittedBy());
        assertEquals("运营小李", queue.records().get(0).getSubmittedByName());
        assertNotNull(queue.records().get(0).getDocCode());
        assertFalse(queue.records().get(0).getDocCode().isBlank());
    }

    @Test
    void rejectRequiresNoteAndKeepsDraftEditable() {
        long docId = draftWithParsedVersion();

        service.submit(docId, 1, OPS_ID);
        assertThrows(BizException.class,
                () -> service.review(docId, 1, new KbDocDtos.ReviewForm(false, "太短"), DOCTOR_ID));

        KbDocDtos.VersionRow rejected = service.review(docId, 1,
                new KbDocDtos.ReviewForm(false, "请补充禁忌症后再提交"), DOCTOR_ID);
        assertEquals("DRAFT", rejected.reviewState());
        assertEquals("请补充禁忌症后再提交", rejected.rejectNote());
    }

    @Test
    void editingInReviewDemotesBackToDraft() {
        long docId = draftWithParsedVersion();

        service.submit(docId, 1, OPS_ID);
        KbDocDtos.EditResult edit = service.editBlocks(docId, 1, new KbDocDtos.EditForm(
                1, List.of(new KbDocDtos.BlockOp("UPDATE_TEXT", 1, "格列美脲 2mg，每日一次。", null, null)),
                "补充用法", false), OPS_ID);

        assertTrue(edit.autoDemoted());
        assertEquals("DRAFT", service.detail(docId).versions().get(0).reviewState());
    }

    @Test
    void publishedVersionCannotBeEdited() {
        long docId = draftWithParsedVersion();

        service.submit(docId, 1, OPS_ID);
        service.review(docId, 1, new KbDocDtos.ReviewForm(true, null), DOCTOR_ID);

        BizException error = assertThrows(BizException.class, () -> service.editBlocks(docId, 1,
                new KbDocDtos.EditForm(1, List.of(new KbDocDtos.BlockOp("UPDATE_TEXT", 1, "改一下", null, null)),
                        "改一下", false), OPS_ID));
        assertEquals(ErrorCode.FORBIDDEN, error.getErrorCode());
    }

    @Test
    void staleRevisionIsRejected() {
        long docId = draftWithParsedVersion();

        // 先做一次编辑把修订号推到 2，再用过期的 baseRevision=1 提交
        service.editBlocks(docId, 1, new KbDocDtos.EditForm(1,
                List.of(new KbDocDtos.BlockOp("UPDATE_TEXT", 1, "格列美脲 2mg。", null, null)), "微调标点", false), OPS_ID);

        BizException error = assertThrows(BizException.class, () -> service.editBlocks(docId, 1,
                new KbDocDtos.EditForm(1, List.of(new KbDocDtos.BlockOp("UPDATE_TEXT", 1, "再改一遍", null, null)),
                        "二次修订", false), OPS_ID));
        assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
    }

    @Test
    void medicalNumbersAreLockedForHighRiskDocs() {
        long docId = service.create(new KbDocDtos.DocumentForm("DM-DRUG-002", "MEDICAL", "格列美脲说明书",
                "L3", null, 10, null), OPS_ID);
        service.createVersion(docId, new KbDocDtos.VersionForm(STORAGE_KEY, "demo.md", "v1.0"), OPS_ID);
        KbDocDtos.PreviewVo preview = service.parse(docId, 1, OPS_ID);

        // 把「2mg」改成「4mg」——L3 文档必须被拦下（防运营手滑改剂量）
        BizException error = assertThrows(BizException.class, () -> service.editBlocks(docId, 1,
                new KbDocDtos.EditForm(preview.revision(),
                        List.of(new KbDocDtos.BlockOp("UPDATE_TEXT", 1, "格列美脲 4mg，每日一次，早餐前服。", null, null)),
                        "调整剂量", false), OPS_ID));
        assertEquals(ErrorCode.UNPROCESSABLE, error.getErrorCode());
    }

    @Test
    void largeChangeNeedsConfirmation() {
        long docId = draftWithParsedVersion();
        String longText = "这一段的正文被整段替换掉，用来触发总量超过三成的二次确认分支。".repeat(6);

        BizException error = assertThrows(BizException.class, () -> service.editBlocks(docId, 1,
                new KbDocDtos.EditForm(1,
                        List.of(new KbDocDtos.BlockOp("UPDATE_TEXT", 1, longText, null, null)),
                        "整段替换", false), OPS_ID));
        assertEquals(ErrorCode.UNPROCESSABLE, error.getErrorCode());

        KbDocDtos.EditResult ok = service.editBlocks(docId, 1, new KbDocDtos.EditForm(1,
                List.of(new KbDocDtos.BlockOp("UPDATE_TEXT", 1, longText, null, null)),
                "整段替换", true), OPS_ID);
        assertEquals(1, ok.changed());
        assertNotNull(ok.warning());
    }

    @Test
    void submitWithoutParsedBlocksIsRejected() {
        long docId = service.create(new KbDocDtos.DocumentForm("DM-DRUG-003", "MEDICAL", "未解析的文档",
                "L1", null, 1, null), OPS_ID);
        service.createVersion(docId, new KbDocDtos.VersionForm(STORAGE_KEY, "demo.md", "v1.0"), OPS_ID);

        BizException error = assertThrows(BizException.class, () -> service.submit(docId, 1, OPS_ID));
        assertEquals(ErrorCode.UNPROCESSABLE, error.getErrorCode());
    }

    /**
     * 详情里的 {@code versions[].parsed} 必须真实反映"解析过没有"。
     *
     * <p>回归用例（2026-12-08 用户报的 bug：上传后没有「提交审阅」按钮）。成因是版本导航走的
     * {@code listByDoc} 不选大字段 {@code blocks_json}，而 {@code parsed} 原先只看这个字段，
     * 于是恒为 false，前端 {@code canSubmit} 永远不成立。这里同时断言"解析前 false、解析后 true"，
     * 断掉"恒为 false"和"恒为 true"两种退化。</p>
     */
    @Test
    void detailVersionsReportParsedState() {
        long docId = service.create(new KbDocDtos.DocumentForm("DM-DRUG-009", "MEDICAL", "解析状态回填",
                "L1", null, 1, null), OPS_ID);
        service.createVersion(docId, new KbDocDtos.VersionForm(STORAGE_KEY, "demo.md", "v1.0"), OPS_ID);

        assertFalse(service.detail(docId).versions().get(0).parsed(), "未解析的版本不能报 parsed");

        service.parse(docId, 1, OPS_ID);

        KbDocDtos.VersionRow version = service.detail(docId).versions().get(0);
        assertTrue(version.parsed(), "解析过的版本必须报 parsed，否则前端没有「提交审阅」按钮");
        assertEquals(1, version.parsedRevision());
    }

    @Test
    void duplicateContentReusesExistingVersion() {
        long docId = draftWithParsedVersion();

        // 同一份原文再传一次：不新建版本，直接返回已有的第 1 版（省一次审阅）
        KbDocDtos.VersionRow again = service.createVersion(docId,
                new KbDocDtos.VersionForm(STORAGE_KEY, "demo.md", "v1.0"), OPS_ID);
        assertEquals(1, again.docVersion());
        Integer versions = jdbc.queryForObject(
                "SELECT COUNT(*) FROM kb_doc_version WHERE doc_id = ?", Integer.class, docId);
        assertEquals(1, versions);
    }

    /** 建好文档、传好第 1 版并解析完成，返回 docId（多数用例的起点）。 */
    @Test
    void deletingDraftReleasesCodeAndHidesDoc() {
        long docId = draftWithParsedVersion();
        String originalCode = jdbc.queryForObject(
                "SELECT doc_code FROM kb_doc WHERE id = ?", String.class, docId);

        service.deleteDraft(docId, OPS_ID);

        // 软删除 + 编码释放：唯一键 uk_kbd_code 含 is_deleted，不释放的话同一编码永远建不回来
        Integer alive = jdbc.queryForObject(
                "SELECT COUNT(*) FROM kb_doc WHERE id = ? AND is_deleted = 0", Integer.class, docId);
        assertEquals(0, alive);
        String released = jdbc.queryForObject(
                "SELECT doc_code FROM kb_doc WHERE id = ?", String.class, docId);
        assertEquals(originalCode + "#" + docId, released);

        // 列表里也不再出现
        boolean stillListed = service.list(null, null, null, null, null, 1, 50).records().stream()
                .anyMatch(row -> row.id() == docId);
        assertFalse(stillListed);

        // 同一个编码立刻可以重新使用（不释放就会撞 uk_kbd_code）
        long again = service.create(new KbDocDtos.DocumentForm(originalCode, "MEDICAL",
                "糖尿病用药说明", "L1", null, 10, null), OPS_ID);
        assertTrue(again > 0);
        assertNotEquals(docId, again);
    }

    @Test
    void deletingDocWithReviewedVersionIsRejected() {
        long docId = draftWithParsedVersion();
        service.submit(docId, 1, OPS_ID);

        BizException error = assertThrows(BizException.class, () -> service.deleteDraft(docId, OPS_ID));

        assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
        // 失败时不能把编码改坏：这条记录必须原样还在
        Integer alive = jdbc.queryForObject(
                "SELECT COUNT(*) FROM kb_doc WHERE id = ? AND is_deleted = 0", Integer.class, docId);
        assertEquals(1, alive);
    }

    /** 用户侧能不能检索到这篇文档（回源校验的真实入口）。 */
    // ------------------------------------------------------------------ T1：索引任务的运营面

    @Test
    void reindexCreatesANewTaskRowInsteadOfReusingTheOldOne() {
        long docId = publishedWithAudience("DM-REINDEX-001", "USER");
        // 发布本身会建一条 INDEX 任务
        assertEquals(1L, countTasks(docId));

        long taskId = indexTaskService.reindex(docId, 1, OPS_ID);

        // 关键断言：是"新增一行"，不是"复用旧行"——否则上一次的失败原因就被覆盖了
        assertEquals(2L, countTasks(docId));
        assertEquals("REINDEX", jdbc.queryForObject(
                "SELECT task_type FROM kb_index_task WHERE id = ?", String.class, taskId));
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM kb_index_task WHERE id = ?", String.class, taskId));
        assertEquals(0, jdbc.queryForObject(
                "SELECT attempt FROM kb_index_task WHERE id = ?", Integer.class, taskId));
        verify(indexJobs).publish(eq(taskId), eq(docId), eq(1), eq("manual"));
        verify(audit).record(eq("kb"), eq("kb_doc_reindex"), anyString(), eq("kb_doc"), eq(docId), anyString());
    }

    @Test
    void reindexRejectsUnpublishedVersion() {
        long docId = draftWithParsedVersion();
        BizException error = assertThrows(BizException.class, () -> indexTaskService.reindex(docId, 1, OPS_ID));
        assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
        assertTrue(error.getMessage().contains("已发布"), error.getMessage());
        // 没有新任务、也没有派发：草稿预跑等于绕过审核
        assertEquals(0L, countTasks(docId));
        verify(indexJobs, never()).publish(anyLong(), any(), any(), anyString());
    }

    @Test
    void reindexRejectsUnknownDocumentAndVersion() {
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> indexTaskService.reindex(999_999L, 1, OPS_ID)).getErrorCode());

        long docId = publishedWithAudience("DM-REINDEX-002", "USER");
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> indexTaskService.reindex(docId, 9, OPS_ID)).getErrorCode());
    }

    @Test
    void recentTasksAreNewestFirstAndCapped() {
        long docId = publishedWithAudience("DM-REINDEX-003", "USER");
        long older = indexTaskService.reindex(docId, 1, OPS_ID);
        long newer = indexTaskService.reindex(docId, 1, OPS_ID);

        List<KbIndexTaskView> tasks = indexTaskService.recentTasks(docId, 10);
        assertEquals(3, tasks.size());
        assertEquals(newer, tasks.get(0).taskId());
        assertEquals(older, tasks.get(1).taskId());
        assertEquals("REINDEX", tasks.get(0).taskType());
        assertEquals(3, tasks.get(0).maxAttempt());

        // limit 会夹到 [1, MAX_TASKS]，0 与负数都按"默认条数"处理
        assertEquals(1, indexTaskService.recentTasks(docId, 1).size());
        assertEquals(3, indexTaskService.recentTasks(docId, 0).size());
    }

    @Test
    void recentTasksRejectsUnknownDocument() {
        // 空数组会让前端以为"这篇文档从没索引过"，而实际是 docId 传错，所以这里要 404 不是 []
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BizException.class, () -> indexTaskService.recentTasks(999_999L, 10)).getErrorCode());
    }

    @Test
    void purgeRemovesOnlyOldFinishedTasks() {
        long docId = publishedWithAudience("DM-REINDEX-004", "USER");
        LocalDateTime now = LocalDateTime.now();
        insertTask(docId, "SUCCESS", now.minusDays(40));
        insertTask(docId, "CANCELLED", now.minusDays(40));
        insertTask(docId, "FAILED", now.minusDays(40));
        insertTask(docId, "SUCCESS", now.minusDays(1));

        int deleted = taskMapper.purgeFinishedBefore(now.minusDays(30));

        // 删掉的是"超过 30 天的成功/取消"；失败任务留作排查依据，未完成的任务没有 finished_at 也不该被删。
        // 原始 5 行 = 发布留下的 1 行 PENDING + 手工插入的 4 行，删 2 剩 3。
        assertEquals(2, deleted);
        assertEquals(3L, countTasks(docId));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM kb_index_task WHERE doc_id = ? AND status = 'FAILED'", Long.class, docId));
    }

    private long countTasks(long docId) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM kb_index_task WHERE doc_id = ?", Long.class, docId);
        return count == null ? 0 : count;
    }

    private void insertTask(long docId, String status, LocalDateTime finishedAt) {
        jdbc.update("INSERT INTO kb_index_task (doc_id, doc_version, task_type, status, attempt, max_attempt, "
                + "finished_at, gmt_create) VALUES (?, ?, 'INDEX', ?, 1, 3, ?, CURRENT_TIMESTAMP)",
                docId, 1, status, java.sql.Timestamp.valueOf(finishedAt));
    }

    private boolean userSees(long docId) {
        return versionMapper.selectVisible(List.of(docId), LocalDateTime.now())
                .stream().anyMatch(row -> row.getDocId().longValue() == docId);
    }

    private long draftWithParsedVersion() {
        long docId = service.create(new KbDocDtos.DocumentForm("DM-DRUG-" + UUID.randomUUID(), "MEDICAL",
                "糖尿病用药说明", "L1", null, 10, null), OPS_ID);
        service.createVersion(docId, new KbDocDtos.VersionForm(STORAGE_KEY, "demo.md", "v1.0"), OPS_ID);
        service.parse(docId, 1, OPS_ID);
        return docId;
    }

    /** 走完「建文档 → 建版本 → 解析 → 提交 → 医生通过」，用来准备"已发布"的样本。 */
    private long publishedWithAudience(String docCode, String audience) {
        long docId = service.create(new KbDocDtos.DocumentForm(docCode, "MEDICAL", "受众测试",
                "L1", audience, 10, null), OPS_ID);
        service.createVersion(docId, new KbDocDtos.VersionForm(STORAGE_KEY, "demo.md", "v1.0"), OPS_ID);
        service.parse(docId, 1, OPS_ID);
        service.submit(docId, 1, OPS_ID);
        service.review(docId, 1, new KbDocDtos.ReviewForm(true, null), DOCTOR_ID);
        return docId;
    }

    private void seedTerms() {
        jdbc.update("INSERT INTO kb_medical_terms (id, term, term_type, note, is_enabled) VALUES (?,?,?,?,?)",
                1L, "格列美脲", "DRUG", null, 1);
        jdbc.update("INSERT INTO kb_medical_terms (id, term, term_type, note, is_enabled) VALUES (?,?,?,?,?)",
                2L, "低血糖", "METRIC", null, 1);
        jdbc.update("INSERT INTO kb_medical_terms (id, term, term_type, note, is_enabled) VALUES (?,?,?,?,?)",
                3L, "mg", "UNIT", null, 1);
    }

    private static String markdown() {
        return """
                # 糖尿病用药说明

                格列美脲 2mg，每日一次，早餐前服。

                ## 注意事项

                出现低血糖时立即进食 15g 碳水，15 分钟后复测。

                ## 禁忌

                1 型糖尿病、糖尿病酮症酸中毒者禁用。
                """;
    }

    private void createSchema() {
        List<String> ddl = List.of(
                "CREATE TABLE kb_doc (id BIGINT AUTO_INCREMENT PRIMARY KEY, doc_code VARCHAR(64), "
                        + "category VARCHAR(16), title VARCHAR(200), risk_level VARCHAR(8), "
                        + "audience VARCHAR(16) DEFAULT 'USER', priority INT, "
                        + "remark VARCHAR(500), created_by BIGINT, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                        + "updated_by BIGINT, gmt_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP, deleted_by BIGINT, "
                        + "deleted_at TIMESTAMP, is_deleted INT DEFAULT 0, "
                        // 真库上这条约束是存在的（V105）；搬进 H2 才能拦住「只写 is_deleted 不写 deleted_by/at」这类缺陷
                        + "CONSTRAINT chk_kbd_del_consistent CHECK ((is_deleted = 0 AND deleted_by IS NULL AND deleted_at IS NULL) "
                        + "OR (is_deleted = 1 AND deleted_by IS NOT NULL AND deleted_at IS NOT NULL)))",
                "CREATE TABLE kb_doc_version (id BIGINT AUTO_INCREMENT PRIMARY KEY, doc_id BIGINT, "
                        + "doc_version INT, source_type VARCHAR(16), storage_key VARCHAR(255), file_type VARCHAR(16), "
                        + "file_size BIGINT, content_hash VARCHAR(64), chunk_count INT, token_count INT, "
                        + "review_state VARCHAR(16), submitted_by BIGINT, submitted_at TIMESTAMP, "
                        + "reviewed_by BIGINT, reviewed_at TIMESTAMP, reject_note VARCHAR(500), "
                        + "published_at TIMESTAMP, effective_from TIMESTAMP, effective_to TIMESTAMP, "
                        + "app_version_label VARCHAR(64), parsed_revision INT, parsed_at TIMESTAMP, "
                        + "parsed_by BIGINT, edited INT DEFAULT 0, blocks_json CLOB, created_by BIGINT, "
                        + "gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                        + "gmt_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
                "CREATE TABLE kb_chunk (id BIGINT AUTO_INCREMENT PRIMARY KEY, doc_id BIGINT, doc_version INT, "
                        + "chunk_index INT, heading_path VARCHAR(512), content CLOB, content_hash VARCHAR(64), "
                        + "token_estimate INT, edited INT DEFAULT 0, char_count INT, strategy VARCHAR(16), "
                        + "block_from INT, block_to INT, page_from INT, page_to INT, "
                        + "chunk_state VARCHAR(16) DEFAULT 'ACTIVE', vector_state VARCHAR(16) DEFAULT 'PENDING', "
                        + "embed_model VARCHAR(64), gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                        + "gmt_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
                "CREATE TABLE kb_index_task (id BIGINT AUTO_INCREMENT PRIMARY KEY, doc_id BIGINT, "
                        + "doc_version INT, parsed_revision INT, task_type VARCHAR(16), status VARCHAR(16), "
                        + "attempt INT DEFAULT 0, max_attempt INT DEFAULT 3, error_code VARCHAR(64), "
                        + "error_msg VARCHAR(500), lease_owner VARCHAR(64), lease_until TIMESTAMP, "
                        + "started_at TIMESTAMP, finished_at TIMESTAMP, created_by BIGINT, "
                        + "gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                        + "gmt_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
                "CREATE TABLE kb_medical_terms (id BIGINT PRIMARY KEY, term VARCHAR(64), term_type VARCHAR(16), "
                        + "note VARCHAR(255), is_enabled INT DEFAULT 1, "
                        + "gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
                // 审阅人资格来自医生域：只建守卫要用的两列，避免把整张表搬进测试
                "CREATE TABLE consultation_doctor (user_id BIGINT PRIMARY KEY, real_name VARCHAR(50), "
                        + "status VARCHAR(16) DEFAULT 'PENDING')",
                // 待审队列会 LEFT JOIN sys_user 取提交人昵称，这里给最小表
                "CREATE TABLE sys_user (user_id BIGINT PRIMARY KEY, nick_name VARCHAR(50))");
        for (String statement : ddl) {
            jdbc.execute(statement);
        }
        // DOCTOR_ID 是已认证医生；OPS_ID 故意不建行，用来验证"有权限点但不是医生"会被拦
        jdbc.update("INSERT INTO consultation_doctor (user_id, real_name, status) VALUES (?, ?, 'APPROVED')",
                DOCTOR_ID, "张医生");
        jdbc.update("INSERT INTO sys_user (user_id, nick_name) VALUES (?, ?)", OPS_ID, "运营小李");
        jdbc.update("INSERT INTO sys_user (user_id, nick_name) VALUES (?, ?)", DOCTOR_ID, "张医生");
    }

    /** 假的原文来源：直接把固定字节交回去，省掉对象存储。 */
    private record FakeDocumentSource(byte[] bytes) implements KbDocumentSource {

        @Override
        public byte[] load(KbDocVersion version) {
            return bytes;
        }
    }
}
