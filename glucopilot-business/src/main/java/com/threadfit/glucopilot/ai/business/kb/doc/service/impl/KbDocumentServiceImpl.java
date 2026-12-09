package com.threadfit.glucopilot.ai.business.kb.doc.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.threadfit.glucopilot.ai.business.kb.chunk.ChunkOptions;
import com.threadfit.glucopilot.ai.business.kb.chunk.DraftChunk;
import com.threadfit.glucopilot.ai.business.kb.chunk.SectionChunker;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDoc;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDocVersion;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbIndexTask;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbMedicalTerm;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbIndexTaskMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbMedicalTermMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbPendingReviewRow;
import com.threadfit.glucopilot.ai.business.kb.doc.dto.KbDocDtos;
import com.threadfit.glucopilot.ai.business.kb.doc.service.KbDocumentService;
import com.threadfit.glucopilot.ai.business.kb.doc.support.BlockEditValidator;
import com.threadfit.glucopilot.ai.business.kb.doc.support.KbBlockCodec;
import com.threadfit.glucopilot.ai.business.kb.doc.support.KbReviewerGuard;
import com.threadfit.glucopilot.ai.business.kb.index.mq.KbIndexJobs;
import com.threadfit.glucopilot.ai.business.kb.index.support.KbDocumentSource;
import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.ai.business.kb.parse.DocumentFormat;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseStats;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParsedDocument;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserRegistry;
import com.threadfit.glucopilot.ai.business.kb.parse.TextNormalizer;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVectorStore;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.audit.OpsAuditRecorder;
import com.threadfit.glucopilot.common.enums.CodeEnum.MediaBizType;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.file.storage.ObjectStorageService;
import com.threadfit.glucopilot.file.vo.FileVos;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 知识库管理端的实现。
 *
 * <h2>三处刻意"不做"</h2>
 * <ol>
 *   <li><b>没有整篇保存</b>：正文只能通过块级修订改（{@link BlockEditValidator}），
 *       否则"审核签字的内容"与"最终入库的内容"会脱钩；</li>
 *   <li><b>没有删除文档</b>：下线用 {@link #archive}，行保留，引用不悬空；</li>
 *   <li><b>没有同步建索引</b>：发布只写 {@code kb_index_task} + 投递 MQ，
 *       索引慢（几十秒）不能拖住运营的点击，失败有补扫与重投兜底。</li>
 * </ol>
 *
 * <h2>解析预览的 stats/warnings 是"那一次解析的产物"</h2>
 * {@code blocks_json} 只存块序列；{@code warnings}（页脚被剔除、启发式标题…）不入库，
 * 只在"点解析"的那次响应里返回——它描述的是"这次怎么解析的"，而不是"内容是什么"。
 * 重新打开预览时 stats 按当前块现算（块可能已被人改过），因此不会撒谎。
 */
@Slf4j
@Service
@RequiredArgsConstructor
    /**
     * <p>知识库文档的写侧与读侧实现：建文档、传版本、解析、块级修订、提交、审阅、下架、
     * 待审队列、删除草稿。</p>
     * <p>四条贯穿全类的约定：</p>
     * <ul>
     *   <li><b>状态流转只用条件 UPDATE</b>：每个流转 SQL 都带旧状态谓词，用影响行数判断"是否抢到"，
     *       抢不到即 409。这样两个运营同时点"提交"不会双写。</li>
     *   <li><b>版本号三件套不要混</b>：{@code doc_version} 对外、{@code parsed_revision} 对内且兼作
     *       块编辑的乐观锁、{@code blocks_json} 是派生物（可由原文重建）。</li>
     *   <li><b>医学文本锁</b>：L2/L3 文档的块编辑必须保持"数字+单位"与药名集合不变，
     *       防运营手滑把 2mg 改成 4mg；判定在 {@link BlockEditValidator}，这里只负责串起来。</li>
     *   <li><b>发布 → 建索引任务 → 投递 MQ</b>：三者顺序固定（先有任务行再投递），
     *       投递失败不影响发布结果，由补扫兜底。</li>
     * </ul>
     */
public class KbDocumentServiceImpl implements KbDocumentService {

    private static final Set<String> CATEGORIES = Set.of("MEDICAL", "PRODUCT");

    private static final Set<String> RISK_LEVELS = Set.of("L1", "L2", "L3");

    /**
     * 受众取值：本文档写给谁看。
     *
     * <p>它决定检索侧可不可见——用户对话的检索池只放 {@code USER} 与 {@code BOTH}（见
     * {@code KbDocVersionMapper.selectVisible}）。之所以在服务层校验而不是只靠数据库 CHECK：
     * CHECK 报的是 3819 引擎错误，运营看不懂；这里能直接回「audience 只能是 USER / DOCTOR / BOTH」。
     */
    private static final Set<String> AUDIENCES = Set.of("USER", "DOCTOR", "BOTH");

    private static final Set<String> EDITABLE_STATES = Set.of("DRAFT", "IN_REVIEW");

    private static final int MAX_TITLE_CHARS = 200;

    private static final int PREVIEW_MAX_LIMIT = 200;

    /** 单篇文档能接受的原文上限与解析器保持一致（30MB）。 */
    private static final long MAX_FILE_BYTES = ParserRegistry.MAX_BYTES;

    /** 切片全文回传上限：正常切片远小于它（目标 300~800 字），超长只可能是整张表格或异常拼接。 */
    private static final int PASSAGE_MAX_CHARS = 4000;

    private static final DateTimeFormatter CODE_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final KbDocMapper docMapper;

    private final KbDocVersionMapper versionMapper;

    private final KbIndexTaskMapper taskMapper;

    private final KbMedicalTermMapper termMapper;

    private final ParserRegistry parserRegistry;

    private final KbBlockCodec blockCodec;

    private final BlockEditValidator editValidator;

    private final SectionChunker sectionChunker;

    private final KbDocumentSource documentSource;

    private final ObjectStorageService objectStorage;

    /** 知识库关闭时没有向量存储；文档管理仍可用，下架清理按实际装配结果执行。 */
    private final ObjectProvider<KbVectorStore> vectorStoreProvider;

    private final KbIndexJobs indexJobs;

    private final OpsAuditRecorder audit;

    private final KbReviewerGuard reviewerGuard;

    @Override
    /**
     * 待审队列（只含非本人提交、按提交时间升序）。
     * <p>分页在 SQL 里做：如果先查全量再在内存里排除自己，页码会随"自己提交的数量"漂移。</p>
     * @param pageNum 页码，从 1 开始
     * @param pageSize 每页条数
     * @return 待审分页结果（含总数，供前端显示"共 N 条待审"）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public ReviewQueue pendingReviews(Long operatorId, int pageNum, int pageSize) {
        int safePageNum = Math.max(pageNum, 1);
        int safePageSize = Math.min(Math.max(pageSize, 1), 100);
        long total = versionMapper.countPendingReviews(operatorId);
        if (total == 0) {
            return new ReviewQueue(safePageNum, safePageSize, 0L, List.of());
        }
        long offset = (long) (safePageNum - 1) * safePageSize;
        List<KbPendingReviewRow> rows = versionMapper.listPendingReviews(operatorId, safePageSize, offset);
        return new ReviewQueue(safePageNum, safePageSize, total, rows);
    }

    @Override
    /**
     * 分页查询文档列表，每行带上"最新版本"的状态、版本号与切片数。
     * <p>最新版本用一个 EXISTS 子查询取 MAX(doc_version) 再比状态：放在 SQL 里做是为了让
     * "按状态筛选"与"分页"共用同一个 WHERE，避免先分页后过滤导致条数不满。</p>
     * @param pageSize 每页条数
     * @return 文档分页结果
     * @param category 类目（MEDICAL / PRODUCT），空值表示不限
     * @param riskLevel 风险级别（L1 / L2 / L3），决定块编辑的允许范围
     * @param reviewState 审阅状态（DRAFT / IN_REVIEW / PUBLISHED / ARCHIVED）
     * @param audience 受众（USER 用户侧 / DOCTOR 医生侧），参与可见性过滤
     * @param keyword 关键词（用户原句或改写后的问句）
     * @param pageNum 页码，从 1 起
     */
    public KbDocPage list(String category, String riskLevel, String reviewState, String audience, String keyword,
                          int pageNum, int pageSize) {
        int safePageNum = Math.max(pageNum, 1);
        int safePageSize = Math.min(Math.max(pageSize, 1), 100);
        String audienceFilter = upper(audience);
        if (audienceFilter != null && !AUDIENCES.contains(audienceFilter)) {
            // 与新建同口径：非法值直接拒绝，而不是"筛不到东西"让运营以为库里没有
            throw new BizException(ErrorCode.BAD_REQUEST, "audience 只能是 USER / DOCTOR / BOTH");
        }
        var wrapper = Wrappers.lambdaQuery(KbDoc.class)
                .eq(StringUtils.hasText(category), KbDoc::getCategory, upper(category))
                .eq(StringUtils.hasText(riskLevel), KbDoc::getRiskLevel, upper(riskLevel))
                .eq(audienceFilter != null, KbDoc::getAudience, audienceFilter)
                .and(StringUtils.hasText(keyword), w -> w
                        .like(KbDoc::getTitle, keyword.trim())
                        .or().like(KbDoc::getDocCode, keyword.trim()))
                .orderByDesc(KbDoc::getGmtModified);
        if (StringUtils.hasText(reviewState)) {
            // 只按"最新版本"的状态筛：历史版本的状态不代表这篇文档现在处在哪一步。
            wrapper.apply("EXISTS (SELECT 1 FROM kb_doc_version v WHERE v.doc_id = kb_doc.id "
                    + "AND v.review_state = {0} AND v.doc_version = "
                    + "(SELECT MAX(v2.doc_version) FROM kb_doc_version v2 WHERE v2.doc_id = kb_doc.id))",
                    upper(reviewState));
        }
        Page<KbDoc> page = docMapper.selectPage(new Page<>(safePageNum, safePageSize), wrapper);
        List<KbDoc> docs = page.getRecords();
        if (docs.isEmpty()) {
            return new KbDocPage(safePageNum, safePageSize, page.getTotal(), List.of());
        }
        List<Long> ids = docs.stream().map(KbDoc::getId).toList();
        Map<Long, KbDocVersion> latest = new HashMap<>();
        for (KbDocVersion version : versionMapper.listByDocs(ids)) {
            // listByDocs 按 doc_id / doc_version DESC 排序，第一次见到的就是最新版本
            latest.putIfAbsent(version.getDocId(), version);
        }
        List<KbDocDtos.DocRow> rows = new ArrayList<>(docs.size());
        for (KbDoc doc : docs) {
            rows.add(toDocRow(doc, latest.get(doc.getId())));
        }
        return new KbDocPage(safePageNum, safePageSize, page.getTotal(), rows);
    }

    @Override
    /**
     * 查询文档详情（含最新版本摘要）。
     * @return 文档详情；文档不存在抛 404
     * @param docId 文档 ID（`kb_doc.id`）
     */
    public KbDocDtos.DocDetail detail(long docId) {
        KbDoc doc = requireDoc(docId);
        List<KbDocVersion> versions = versionMapper.listByDoc(docId);
        List<KbDocDtos.VersionRow> rows = new ArrayList<>(versions.size());
        for (KbDocVersion version : versions) {
            rows.add(toVersionRow(version));
        }
        return new KbDocDtos.DocDetail(toDocRow(doc, versions.isEmpty() ? null : versions.get(0)),
                doc.getRemark(), rows);
    }

    @Override
    /**
     * 新建文档主记录。
     * <p>编码在全库（含已删除行）必须唯一：唯一键含删除标记，所以这里查重时也带上已删除行，
     * 否则删掉的编码会被复用、历史审计对不上。</p>
     * @return 新文档主键
     * @param form 请求体（字段校验见 DTO 上的注解）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public long create(KbDocDtos.DocumentForm form, Long operatorId) {
        if (form == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        String category = upper(form.category());
        if (category == null || !CATEGORIES.contains(category)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "category 只能是 MEDICAL 或 PRODUCT");
        }
        String riskLevel = upper(form.riskLevel());
        if (riskLevel == null) {
            riskLevel = "L2";
        }
        if (!RISK_LEVELS.contains(riskLevel)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "riskLevel 只能是 L1 / L2 / L3");
        }
        String title = trim(form.title());
        if (title == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "标题必填");
        }
        if (title.length() > MAX_TITLE_CHARS) {
            throw new BizException(ErrorCode.BAD_REQUEST, "标题不能超过 " + MAX_TITLE_CHARS + " 字");
        }
        // 受众留空按 USER：绝大多数文档是写给用户的，默认值应当是最常见的那一种。
        String audience = upper(form.audience());
        if (audience == null) {
            audience = "USER";
        }
        if (!AUDIENCES.contains(audience)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "audience 只能是 USER / DOCTOR / BOTH");
        }
        String docCode = trim(form.docCode());
        if (docCode == null) {
            docCode = "KB-" + LocalDateTime.now().format(CODE_DATE) + "-"
                    + Long.toHexString(System.nanoTime()).substring(6).toUpperCase(Locale.ROOT);
        } else if (docCode.length() > 64) {
            throw new BizException(ErrorCode.BAD_REQUEST, "文档编码不能超过 64 字符");
        }
        if (docMapper.countByDocCodeIncludeDeleted(docCode) > 0) {
            throw new BizException(ErrorCode.CONFLICT, "文档编码已存在：" + docCode);
        }
        KbDoc doc = new KbDoc();
        doc.setDocCode(docCode);
        doc.setCategory(category);
        doc.setTitle(title);
        doc.setRiskLevel(riskLevel);
        doc.setAudience(audience);
        doc.setPriority(form.priority() == null ? 100 : form.priority());
        doc.setRemark(trim(form.remark()));
        doc.setCreatedBy(operatorId);
        doc.setUpdatedBy(operatorId);
        docMapper.insert(doc);
        audit.record("kb", "kb_doc_create", "新建知识库文档", "kb_doc", doc.getId(),
                "{\"category\":\"" + category + "\",\"riskLevel\":\"" + riskLevel
                        + "\",\"audience\":\"" + audience + "\"}");
        return doc.getId();
    }

    @Override
    /**
     * 生成一次性上传凭证。
     * @return 凭证（storageKey、上传地址、有效期）
     * @param docId 文档 ID（`kb_doc.id`）
     * @param fileName 原始文件名（用于判定格式与展示，不做路径拼接）
     * @param sizeBytes 字节数（客户端声明值，服务端会与存储实际大小比对）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public KbDocDtos.UploadCredentialVo uploadCredential(long docId, String fileName, long sizeBytes,
                                                         Long operatorId) {
        requireDoc(docId);
        String ext = extensionOf(fileName);
        if (ext == null || DocumentFormat.byExtension(ext).isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "只支持 " + String.join(" / ", DocumentFormat.allExtensions()) + " 格式");
        }
        if (sizeBytes <= 0 || sizeBytes > MAX_FILE_BYTES) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "文件大小需在 1 字节到 " + (MAX_FILE_BYTES / 1024 / 1024) + "MB 之间");
        }
        FileVos.UploadCredential credential = objectStorage.createUploadCredential(
                MediaBizType.KB_DOCUMENT, ext, sizeBytes, operatorId);
        return new KbDocDtos.UploadCredentialVo(credential.getStorageKey(), credential.getUploadUrl(),
                credential.getExpireIn() == null ? ObjectStorageService.EXPIRE_SECONDS
                        : credential.getExpireIn().intValue());
    }

    @Override
    /**
     * 登记新版本：校验文件是否真的存在且大小一致，算内容指纹，同指纹直接复用旧版本。
     * <p>复用而不是新建，是为了让"同一份文件重复上传"不产生重复的块与重复的向量；
     * 返回的是<b>已存在的</b>那一版，调用方据此提示"该文件未变化"。</p>
     * @return 新建或复用的版本行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param form 请求体（字段校验见 DTO 上的注解）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public KbDocDtos.VersionRow createVersion(long docId, KbDocDtos.VersionForm form, Long operatorId) {
        requireDoc(docId);
        if (form == null || !StringUtils.hasText(form.storageKey())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "storageKey 必填（先上传取凭证再回传对象 key）");
        }
        String storageKey = form.storageKey().trim();
        if (!objectStorage.objectExists(storageKey)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "对象不存在或尚未上传完成：" + storageKey);
        }
        long size = objectStorage.objectSize(storageKey);
        if (size <= 0 || size > MAX_FILE_BYTES) {
            throw new BizException(ErrorCode.BAD_REQUEST, "文件大小不合法：" + size);
        }
        String ext = extensionOf(form.fileName() != null ? form.fileName() : storageKey);
        if (ext == null || DocumentFormat.byExtension(ext).isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "无法从文件名判断格式，请带上 fileName");
        }
        String hash = sha256(storageKey, size);
        KbDocVersion existing = versionMapper.selectByContentHash(docId, hash);
        if (existing != null) {
            // 同内容重复上传不是错误：直接指回已有版本，避免同一份内容产生两个"第 N 版"
            log.info("知识库内容未变化，复用已有版本 docId={} version={}", docId, existing.getDocVersion());
            return toVersionRow(versionMapper.selectFull(docId, existing.getDocVersion()));
        }
        Integer max = versionMapper.selectMaxDocVersion(docId);
        int next = max == null ? 1 : max + 1;
        KbDocVersion version = new KbDocVersion();
        version.setDocId(docId);
        version.setDocVersion(next);
        version.setSourceType("UPLOAD");
        version.setStorageKey(storageKey);
        version.setFileType(ext);
        version.setFileSize(size);
        version.setContentHash(hash);
        version.setChunkCount(0);
        version.setTokenCount(0);
        version.setReviewState("DRAFT");
        version.setParsedRevision(0);
        version.setEdited(0);
        version.setAppVersionLabel(trim(form.appVersionLabel()));
        version.setCreatedBy(operatorId);
        versionMapper.insert(version);
        audit.record("kb", "kb_version_create", "上传知识库文档版本", "kb_doc_version", version.getId(),
                "{\"docId\":" + docId + ",\"docVersion\":" + next + ",\"fileType\":\"" + ext + "\"}");
        return toVersionRow(versionMapper.selectFull(docId, next));
    }

    @Override
    /**
     * 解析：读原文 → 解析成块 → 写回 blocks_json，并把 parsed_revision 加一。
     * <p>解析结果落库而不是每次重算：30MB 的 PDF 每次预览都重解析既慢又可能漂移，
     * 落库后才能做块级编辑（编辑要有稳定的对象可改）。</p>
     * @return 解析预览
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public KbDocDtos.PreviewVo parse(long docId, int docVersion, Long operatorId) {
        KbDocVersion version = requireVersionFull(docId, docVersion);
        requireEditable(version);
        if (!StringUtils.hasText(version.getStorageKey())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "该版本没有原文对象，无法解析");
        }
        byte[] bytes = documentSource.load(version);
        DocumentFormat format = DocumentFormat.byExtension(version.getFileType())
                .orElseThrow(() -> new BizException(ErrorCode.BAD_REQUEST,
                        "无法识别格式：" + version.getFileType()));
        String fileName = "kb-" + docId + "-v" + docVersion + "." + version.getFileType();
        String mediaType = format.mediaTypes().isEmpty() ? null : format.mediaTypes().get(0);
        ParsedDocument document = parserRegistry.parse(new ParseSource(bytes, fileName, mediaType));
        List<Block> blocks = document.blocks();
        String json = blockCodec.toJson(blocks);
        int updated = versionMapper.updateParseResult(version.getId(), json, LocalDateTime.now(), operatorId,
                version.getParsedRevision() == null ? 0 : version.getParsedRevision());
        if (updated == 0) {
            throw new BizException(ErrorCode.CONFLICT, "这个版本刚被其他人重新解析过，请刷新后再试");
        }
        audit.record("kb", "kb_version_parse", "解析知识库文档", "kb_doc_version", version.getId(),
                "{\"docId\":" + docId + ",\"docVersion\":" + docVersion + ",\"blocks\":" + blocks.size() + "}");
        return toPreview(document.title(), format.name(), version.getParsedRevision() + 1, false,
                document.stats(), document.warnings(), blocks, 0, 50, null);
    }

    @Override
    /**
     * 读取块级预览（分页 + 关键词过滤）。统计信息按当前块现算，不读历史 stats。
     * @return 预览结果
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param offset 偏移量（0 起，用于分页或按字符位置截取）
     * @param limit 返回条数上限（调用方需保证已夹取到合法区间）
     * @param keyword 关键词（用户原句或改写后的问句）
     */
    public KbDocDtos.PreviewVo preview(long docId, int docVersion, int offset, int limit, String keyword) {
        KbDocVersion version = requireVersionFull(docId, docVersion);
        List<Block> blocks = blockCodec.fromJson(version.getBlocksJson());
        if (blocks.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "该版本还没有解析结果，请先点「解析」");
        }
        String title = firstHeading(blocks);
        return toPreview(title, formatNameOf(version), version.getParsedRevision(), isEdited(version),
                statsOf(blocks), List.of(), blocks, offset, limit, keyword);
    }

    @Override
    /**
     * 应用块级修订。
     * <p>顺序：校验 baseRevision（乐观锁）→ 校验理由 → 校验医学文本锁与层级/长度 →
     * 条件 UPDATE 写回（带 parsed_revision 谓词）→ 若版本处于 IN_REVIEW 则自动打回 DRAFT。
     * 打回是为了让"改了内容还在等人审"这件事不可能发生。</p>
     * @return 修订结果
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param form 请求体（字段校验见 DTO 上的注解）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public KbDocDtos.EditResult editBlocks(long docId, int docVersion, KbDocDtos.EditForm form, Long operatorId) {
        KbDocVersion version = requireVersionFull(docId, docVersion);
        requireEditable(version);
        if (form == null || form.baseRevision() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请带上 baseRevision（预览里返回的 revision）");
        }
        if (!form.baseRevision().equals(version.getParsedRevision())) {
            throw new BizException(ErrorCode.CONFLICT, "内容已被其他人修改（当前修订号 "
                    + version.getParsedRevision() + "），请刷新后再改");
        }
        BlockEditValidator.requireReason(form.reason());
        List<Block> blocks = blockCodec.fromJson(version.getBlocksJson());
        if (blocks.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "该版本还没有解析结果，请先点「解析」");
        }
        String riskLevel = docMapper.selectRiskLevelById(docId);
        List<KbMedicalTerm> terms = termMapper.selectEnabled();
        BlockEditValidator.Outcome outcome = editValidator.apply(blocks, form.ops(), riskLevel, terms,
                Boolean.TRUE.equals(form.confirmLargeChange()));
        String json = blockCodec.toJson(outcome.blocks());
        LocalDateTime now = LocalDateTime.now();
        int updated = versionMapper.updateBlocks(version.getId(), json, now, operatorId, form.baseRevision());
        if (updated == 0) {
            throw new BizException(ErrorCode.CONFLICT, "内容已被其他人修改，请刷新后再改");
        }
        boolean autoDemoted = false;
        if ("IN_REVIEW".equals(version.getReviewState())) {
            // 审阅人看到的必须是最新内容：内容一改就退回草稿重新走提交
            autoDemoted = versionMapper.demoteToDraft(version.getId()) > 0;
        }
        audit.record("kb", "kb_version_edit", "块级修订知识库文档", "kb_doc_version", version.getId(),
                "{\"docId\":" + docId + ",\"docVersion\":" + docVersion + ",\"changed\":" + outcome.changed()
                        + ",\"reason\":\"" + escape(form.reason().trim()) + "\"}");
        int revision = form.baseRevision() + 1;
        return new KbDocDtos.EditResult(revision, outcome.changed(), autoDemoted, outcome.charCount(),
                outcome.blocks().size(), outcome.warning());
    }

    @Override
    /**
     * 切片预览：用默认参数试切一遍，只读不落库。
     * @return 切片列表与 token 汇总
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param limit 返回条数上限（调用方需保证已夹取到合法区间）
     */
    public KbDocDtos.ChunkPreviewVo chunkPreview(long docId, int docVersion, int limit) {
        KbDocVersion version = requireVersionFull(docId, docVersion);
        List<Block> blocks = blockCodec.fromJson(version.getBlocksJson());
        if (blocks.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "该版本还没有解析结果，请先点「解析」");
        }
        List<DraftChunk> chunks = sectionChunker.chunk(blocks, ChunkOptions.defaults());
        int totalTokens = 0;
        for (DraftChunk chunk : chunks) {
            totalTokens += chunk.tokenEstimate();
        }
        int max = Math.min(Math.max(limit, 1), PREVIEW_MAX_LIMIT);
        List<KbDocDtos.ChunkVo> rows = new ArrayList<>();
        String warning = null;
        for (DraftChunk chunk : chunks) {
            if (chunk.warning() != null && warning == null) {
                warning = chunk.warning();
            }
            if (rows.size() >= max) {
                continue;
            }
            rows.add(new KbDocDtos.ChunkVo(chunk.chunkIndex(), chunk.headingPath(), chunk.tokenEstimate(),
                    chunk.charCount(), chunk.strategy() == null ? null : chunk.strategy().name(),
                    preview(chunk.content(), 80), preview(chunk.content(), PASSAGE_MAX_CHARS)));
        }
        return new KbDocDtos.ChunkPreviewVo(chunks.size(), totalTokens, rows, warning);
    }

    @Override
    /**
     * 提交审阅：DRAFT → IN_REVIEW，要求已经解析出块（否则审阅人看到的是空文档）。
     * @return 提交后的版本行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public KbDocDtos.VersionRow submit(long docId, int docVersion, Long operatorId) {
        KbDocVersion version = requireVersionFull(docId, docVersion);
        if (!"DRAFT".equals(version.getReviewState())) {
            throw new BizException(ErrorCode.CONFLICT, "只有草稿可以提交审阅（当前 " + version.getReviewState() + "）");
        }
        if (!StringUtils.hasText(version.getBlocksJson())) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "请先解析并确认解析结果，再提交审阅");
        }
        int updated = versionMapper.markSubmitted(version.getId(), operatorId, LocalDateTime.now());
        if (updated == 0) {
            throw new BizException(ErrorCode.CONFLICT, "状态已变化，请刷新后再试");
        }
        audit.record("kb", "kb_version_submit", "提交知识库文档审阅", "kb_doc_version", version.getId(),
                "{\"docId\":" + docId + ",\"docVersion\":" + docVersion + "}");
        return toVersionRow(versionMapper.selectFull(docId, docVersion));
    }

    @Override
    /**
     * 审阅：通过则发布并触发索引，驳回则退回草稿。
     * <p>三道前置校验：不能审自己提交的（否则"提交人≠审阅人"形同虚设）、必须是已认证医生
     * （{@link KbReviewerGuard}）、驳回必须写原因。</p>
     * @return 审阅后的版本行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param form 请求体（字段校验见 DTO 上的注解）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public KbDocDtos.VersionRow review(long docId, int docVersion, KbDocDtos.ReviewForm form, Long operatorId) {
        KbDocVersion version = requireVersionFull(docId, docVersion);
        if (!"IN_REVIEW".equals(version.getReviewState())) {
            throw new BizException(ErrorCode.CONFLICT, "只有待审阅的版本可以审阅（当前 " + version.getReviewState() + "）");
        }
        if (operatorId != null && operatorId.equals(version.getSubmittedBy())) {
            // 自己写、自己批等于没有审阅；这条约束在服务层，权限点管不了
            throw new BizException(ErrorCode.FORBIDDEN, "不能审阅自己提交的文档，请换一个人复核");
        }
        if (!reviewerGuard.approvedDoctor(operatorId)) {
            // 权限点只说明"被允许做审核动作"，不说明"有资格判断医学内容"：
            // 通过/驳回都要留下一个有执照的人，否则审计链断在这里
            throw new BizException(ErrorCode.FORBIDDEN,
                    "审阅知识库内容需要已通过认证的医生账号（当前账号不是 APPROVED 医生）");
        }
        boolean approve = form != null && Boolean.TRUE.equals(form.approve());
        LocalDateTime now = LocalDateTime.now();
        if (!approve) {
            String note = form == null ? null : trim(form.note());
            if (note == null || note.length() < BlockEditValidator.MIN_REASON_CHARS) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "驳回必须写明原因（至少 " + BlockEditValidator.MIN_REASON_CHARS + " 个字）");
            }
            if (versionMapper.markRejected(version.getId(), operatorId, now, note) == 0) {
                throw new BizException(ErrorCode.CONFLICT, "状态已变化，请刷新后再试");
            }
            audit.record("kb", "kb_version_reject", "驳回知识库文档", "kb_doc_version", version.getId(),
                    "{\"docId\":" + docId + ",\"docVersion\":" + docVersion + "}");
            return toVersionRow(versionMapper.selectFull(docId, docVersion));
        }
        if (version.getParsedRevision() == null || !StringUtils.hasText(version.getBlocksJson())) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "该版本没有解析结果，不能发布");
        }
        if (versionMapper.markPublished(version.getId(), operatorId, now) == 0) {
            throw new BizException(ErrorCode.CONFLICT, "状态已变化，请刷新后再试");
        }
        // 发布 → 建索引任务 → 投递 MQ；索引慢，不能拖住这次点击
        KbIndexTask task = new KbIndexTask();
        task.setDocId(docId);
        task.setDocVersion(docVersion);
        task.setParsedRevision(version.getParsedRevision());
        task.setTaskType("INDEX");
        task.setStatus("PENDING");
        task.setAttempt(0);
        task.setMaxAttempt(3);
        task.setCreatedBy(operatorId);
        taskMapper.insert(task);
        boolean dispatched = indexJobs.publish(task.getId(), docId, docVersion, "publish");
        audit.record("kb", "kb_version_publish", "发布知识库文档", "kb_doc_version", version.getId(),
                "{\"docId\":" + docId + ",\"docVersion\":" + docVersion + ",\"taskId\":" + task.getId()
                        + ",\"dispatched\":" + dispatched + "}");
        return toVersionRow(versionMapper.selectFull(docId, docVersion));
    }

    @Override
    /**
     * 删除草稿文档：只允许最新版本仍为 DRAFT，删除前先释放编码。
     * <p>释放编码与置删除位必须是<b>同一条 UPDATE</b>：分两条写会出现"编码已改、行还活着"的半成品
     * （第二条失败时行仍占用旧编码与新编码两边，谁都建不了）。</p>
     * @param docId 文档 ID（`kb_doc.id`）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public void deleteDraft(long docId, Long operatorId) {
        KbDoc doc = requireDoc(docId);
        List<KbDocVersion> versions = versionMapper.listByDoc(docId);
        for (KbDocVersion version : versions) {
            String state = version.getReviewState();
            if ("IN_REVIEW".equals(state) || "PUBLISHED".equals(state)) {
                throw new BizException(ErrorCode.CONFLICT,
                        "文档有版本处于 " + state + "，不能删除：请先驳回或下架（当前 v" + version.getDocVersion() + "）");
            }
        }
        // 释放编码与软删除必须在同一条 UPDATE 里：拆两步时中间失败会留下「编码改了、行还活着」的半成品。
        // 三个删除列也要一起写——chk_kbd_del_consistent 要求 is_deleted=1 时 deleted_by/deleted_at 非空，
        // MyBatis-Plus 的 deleteById 只写 is_deleted，会直接撞约束（真机上 500 过一次）。
        String released = doc.getDocCode() + "#" + docId;
        int affected = docMapper.releaseCodeAndDelete(docId, released, operatorId, LocalDateTime.now());
        if (affected == 0) {
            throw new BizException(ErrorCode.CONFLICT, "文档已被删除或正在被他人修改，请刷新后重试");
        }
        audit.record("kb", "kb_doc_delete", "删除知识库草稿", "kb_doc", docId,
                "{\"docCode\":\"" + doc.getDocCode().replace("\"", "'") + "\",\"releasedAs\":\"" + released
                        + "\",\"versions\":" + versions.size() + "}");
        log.info("知识库草稿已删除 docId={} 版本数={} 编码释放为 {}", docId, versions.size(), released);
    }

    @Override
    /**
     * 下架：置 ARCHIVED 并让检索面立刻失效。
     * <p>先改 MySQL 再删 PG 向量：即便删除失败，检索时的回源校验（按 review_state/有效期过滤）
     * 也会把这块挡掉，所以这一步失败只告警、不阻断下架。</p>
     * @return 下架后的版本行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public KbDocDtos.VersionRow archive(long docId, int docVersion, Long operatorId) {
        KbDocVersion version = requireVersionFull(docId, docVersion);
        if (!"PUBLISHED".equals(version.getReviewState())) {
            throw new BizException(ErrorCode.CONFLICT, "只有已发布的版本可以下架（当前 " + version.getReviewState() + "）");
        }
        if (versionMapper.markArchived(version.getId(), LocalDateTime.now()) == 0) {
            throw new BizException(ErrorCode.CONFLICT, "状态已变化，请刷新后再试");
        }
        // 下架「最新版本」在语义上就是回滚：把上一个曾被退役的版本恢复为已发布。
        // 不恢复的话该文档会整体从检索面消失——退役时旧版本的 effective_to 已被钉成退役时刻，
        // 只把状态改回 PUBLISHED 依然算"已过期"，所以 reviveArchived 会连 effective_to 一起清空。
        Long revivedVersionId = null;
        try {
            Long previousId = versionMapper.selectPreviousArchivedId(docId, docVersion);
            if (previousId != null && versionMapper.reviveArchived(previousId) > 0) {
                revivedVersionId = previousId;
                log.info("下架后回滚到上一个版本 docId={} 下架={} 恢复={}", docId, docVersion, previousId);
            }
        } catch (RuntimeException e) {
            // 状态已改，不能因为回滚失败就报错；但要留下明确线索：此刻该文档可能整篇不可检索
            log.error("下架后回滚失败 docId={} version={}（该文档可能暂时不可检索，请人工确认）",
                    docId, docVersion, e);
        }
        boolean purged = false;
        KbVectorStore vectorStore = vectorStoreProvider.getIfAvailable();
        if (vectorStore != null) {
            try {
                // 状态已下架后再清理向量；检索侧仍需回源校验，清理失败不能恢复已下架内容。
                // 只清这一版：同文档的其它 PUBLISHED 版本可能还在有效期窗口内服务
                vectorStore.deleteByDocVersion(docId, docVersion);
                purged = true;
            } catch (RuntimeException e) {
                log.warn("下架后清理向量失败，需人工重试 docId={} version={}", docId, docVersion, e);
            }
        } else {
            // 没有向量后端不等于清理成功，审计中保留 vectorPurged=false。
            log.info("知识库向量后端未启用，跳过下架向量清理 docId={} version={}", docId, docVersion);
        }
        audit.record("kb", "kb_version_archive", "下架知识库文档", "kb_doc_version", version.getId(),
                "{\"docId\":" + docId + ",\"docVersion\":" + docVersion + ",\"vectorPurged\":" + purged
                        + ",\"revivedVersionId\":" + revivedVersionId + "}");
        return toVersionRow(versionMapper.selectFull(docId, docVersion));
    }

    // ---------------------------------------------------------------- 内部

    @Override
    /**
     * 修改受众。
     * @return 更新后的文档行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param form 请求体（字段校验见 DTO 上的注解）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public KbDocDtos.DocRow changeAudience(long docId, KbDocDtos.AudienceForm form, Long operatorId) {
        KbDoc doc = requireDoc(docId);
        String target = form == null ? null : upper(form.audience());
        if (target == null || !AUDIENCES.contains(target)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "audience 只能是 USER / DOCTOR / BOTH");
        }
        // 与块级编辑同口径：改可见范围必须说明理由，否则审计只有"谁改的"、没有"为什么改"
        BlockEditValidator.requireReason(form.reason());
        String before = doc.getAudience() == null ? "USER" : doc.getAudience();
        if (before.equals(target)) {
            // 幂等：重复提交同一个值不写库也不留痕，避免审计里出现一串无意义的"改成了原值"
            return toDocRow(doc, latestVersionOf(docId));
        }
        if (docMapper.updateAudience(docId, target, operatorId, LocalDateTime.now()) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "文档不存在或已删除：" + docId);
        }
        audit.record("kb", "kb_doc_audience", "修改知识库文档受众", "kb_doc", docId,
                "{\"before\":\"" + before + "\",\"after\":\"" + target + "\",\"reason\":\""
                        + form.reason().trim().replace("\"", "'") + "\"}");
        KbDoc fresh = requireDoc(docId);
        return toDocRow(fresh, latestVersionOf(docId));
    }

    private KbDocVersion latestVersionOf(long docId) {
        List<KbDocVersion> versions = versionMapper.listByDoc(docId);
        return versions.isEmpty() ? null : versions.get(0);
    }

    private KbDoc requireDoc(long docId) {
        KbDoc doc = docMapper.selectById(docId);
        if (doc == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "文档不存在：" + docId);
        }
        return doc;
    }

    private KbDocVersion requireVersionFull(long docId, int docVersion) {
        KbDocVersion version = versionMapper.selectFull(docId, docVersion);
        if (version == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "版本不存在：" + docId + " / v" + docVersion);
        }
        return version;
    }

    /** 已发布/已下架的内容一律不能就地改：审核签字的内容改了就必须重新审。 */
    private void requireEditable(KbDocVersion version) {
        if (!EDITABLE_STATES.contains(version.getReviewState())) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "已发布或已下架的内容不能直接修改，请新建草稿版本");
        }
    }

    private KbDocDtos.DocRow toDocRow(KbDoc doc, KbDocVersion latest) {
        return new KbDocDtos.DocRow(doc.getId(), doc.getDocCode(), doc.getCategory(), doc.getTitle(),
                doc.getRiskLevel(), doc.getAudience() == null ? "USER" : doc.getAudience(),
                doc.getPriority(),
                latest == null ? null : latest.getDocVersion(),
                latest == null ? null : latest.getReviewState(),
                latest == null ? null : latest.getChunkCount(),
                latest == null ? null : latest.getTokenCount(),
                doc.getGmtModified() == null ? doc.getGmtCreate() : doc.getGmtModified());
    }

    /**
     * 版本行：{@code parsed} 表示"这个版本已经有块序列，可以预览/复核/提交审阅"。
     *
     * <p>不能只看 {@code blocks_json} 是否存在：详情页的版本导航走 {@code listByDoc}，
     * 那条 SQL 故意不选大字段 {@code blocks_json}（一页可能十几个版本），于是这里的实体
     * 永远读不到它，{@code parsed} 会恒为 false，前端「提交审阅」按钮就永远不出现
     * （2026-12-08 用户报的 bug）。</p>
     *
     * <p>{@code parsed_revision} 是"解析过几次"的计数器，只有解析成功才 +1，且那条查询是选它的；
     * 两者取或即可：有块序列（走 selectFull 的路径），或者解析过至少一次（走 listByDoc 的路径）。</p>
     *
     * @param version 版本实体，可能来自 {@code selectFull}（含 blocks_json）或 {@code listByDoc}（不含）
     * @return 对外版本行；入参为 {@code null} 时返回 {@code null}
     */
    private KbDocDtos.VersionRow toVersionRow(KbDocVersion version) {
        if (version == null) {
            return null;
        }
        boolean parsed = StringUtils.hasText(version.getBlocksJson())
                || (version.getParsedRevision() != null && version.getParsedRevision() > 0);
        return new KbDocDtos.VersionRow(version.getDocVersion(), version.getReviewState(), version.getSourceType(),
                version.getFileType(), version.getFileSize(), version.getChunkCount(), version.getTokenCount(),
                version.getParsedRevision(), parsed, isEdited(version),
                version.getSubmittedAt(), version.getReviewedAt(), version.getPublishedAt(),
                version.getRejectNote(), version.getGmtCreate());
    }

    private KbDocDtos.PreviewVo toPreview(String title, String format, int revision, boolean edited,
                                          ParseStats stats, List<ParseWarning> warnings, List<Block> blocks,
                                          int offset, int limit, String keyword) {
        int max = Math.min(Math.max(limit, 1), PREVIEW_MAX_LIMIT);
        int from = Math.max(offset, 0);
        String needle = keyword == null ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<KbDocDtos.BlockVo> rows = new ArrayList<>();
        List<KbDocDtos.OutlineNode> outline = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            String text = textOf(block);
            if (block instanceof Block.Heading heading) {
                outline.add(new KbDocDtos.OutlineNode(heading.level(), heading.text(), heading.pageNum(), i));
            }
            if (needle != null && !needle.isEmpty() && !text.toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            int position = total++;
            if (position < from || rows.size() >= max) {
                continue;
            }
            rows.add(new KbDocDtos.BlockVo(i, KbBlockCodec.typeOf(block), levelOf(block), pageOf(block), text,
                    preview(text, 120), text.codePointCount(0, text.length()), true, edited));
        }
        return new KbDocDtos.PreviewVo(revision, edited, LocalDateTime.now(), title, format, stats, warnings,
                rows, total, from + rows.size() < total, outline);
    }

    /** 按当前块现算 stats：块被改过之后，解析时那份 stats 就不再成立。 */
    private ParseStats statsOf(List<Block> blocks) {
        int headings = 0;
        int chars = 0;
        int pages = 0;
        for (Block block : blocks) {
            if (block instanceof Block.Heading) {
                headings++;
            }
            String text = textOf(block);
            chars += text.codePointCount(0, text.length());
            pages = Math.max(pages, pageOf(block));
        }
        return new ParseStats(Math.max(pages, 1), headings, blocks.size(), chars, 0, false, 0, null,
                TextNormalizer.VERSION, 0L);
    }

    private static String firstHeading(List<Block> blocks) {
        for (Block block : blocks) {
            if (block instanceof Block.Heading heading && StringUtils.hasText(heading.text())) {
                return heading.text();
            }
        }
        return "";
    }

    private static String formatNameOf(KbDocVersion version) {
        return DocumentFormat.byExtension(version.getFileType()).map(Enum::name).orElse("UNKNOWN");
    }

    private static boolean isEdited(KbDocVersion version) {
        return version.getEdited() != null && version.getEdited() == 1;
    }

    private static Integer levelOf(Block block) {
        return block instanceof Block.Heading heading ? heading.level() : null;
    }

    private static int pageOf(Block block) {
        return switch (block) {
            case Block.Heading h -> h.pageNum();
            case Block.Paragraph p -> p.pageNum();
            case Block.Table t -> t.pageNum();
            case Block.Code c -> c.pageNum();
            case Block.ImageRef i -> i.pageNum();
            case Block.PageBreak b -> b.pageNum();
        };
    }

    private static String textOf(Block block) {
        return switch (block) {
            case Block.Heading h -> nullToEmpty(h.text());
            case Block.Paragraph p -> nullToEmpty(p.text());
            case Block.Code c -> nullToEmpty(c.text());
            case Block.Table t -> t.render();
            case Block.ImageRef i -> "（图片：" + nullToEmpty(i.alt()) + "）";
            case Block.PageBreak b -> "";
        };
    }

    private static String preview(String text, int max) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\n', ' ').strip();
        if (flat.codePointCount(0, flat.length()) <= max) {
            return flat;
        }
        int end = flat.offsetByCodePoints(0, max);
        return flat.substring(0, end) + "…";
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 流式算 sha256：30MB 原文不进堆内存（{@code openObject} 分片读）。 */
    private String sha256(String storageKey, long size) {
        try (InputStream in = objectStorage.openObject(storageKey, 0, size)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "读取对象失败，请确认上传已完成");
        }
    }

    private static String upper(String value) {
        return StringUtils.hasText(value) ? value.trim().toUpperCase(Locale.ROOT) : null;
    }

    private static String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
