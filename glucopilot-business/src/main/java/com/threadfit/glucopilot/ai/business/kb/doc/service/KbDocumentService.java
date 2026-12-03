package com.threadfit.glucopilot.ai.business.kb.doc.service;

import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbPendingReviewRow;
import com.threadfit.glucopilot.ai.business.kb.doc.dto.KbDocDtos;

import java.util.List;

/**
 * 知识库管理端：文档 → 版本 → 解析 → 块级修订 → 提交 → 审阅 → 发布（最小闭环）。
 *
 * <h2>状态机只有一条主干</h2>
 * <pre>
 *   DRAFT --submit--> IN_REVIEW --approve--> PUBLISHED --archive--> ARCHIVED
 *     ^                   |
 *     +-----reject--------+
 *     ^                   |
 *     +----(编辑自动打回)--+
 * </pre>
 * 每个箭头都由 {@code KbDocVersionMapper} 里的条件 UPDATE 实现，服务层只负责"抢不到就报 409"。
 *
 * <h2>为什么写方法都显式要 {@code operatorId}</h2>
 * 服务层不读 {@code SecurityUtils}/{@code RequestContext}：一是它要能在单测里直接调用，
 * 二是"谁提交的、谁审阅的"必须由调用方明确给出——顺手从 ThreadLocal 里取，
 * 会在异步线程（比如发布后投递 MQ 的回调）里悄悄变成 null 或上一个请求的人。
 *
 * <h2>为什么没有"删除文档"</h2>
 * 已发布过的文档删掉会让 {@code kb_query_log} 里的引用悬空、让"为什么模型这么回答"无法回溯。
 * 下线用 {@link #archive(long, int, Long)}：状态转 ARCHIVED、向量删除，行仍在。
 */
public interface KbDocumentService {

    /** 列表（可按最新版本状态、受众筛选）。 */
    KbDocPage list(String category, String riskLevel, String reviewState, String audience, String keyword,
                   int pageNum, int pageSize);

    /** 详情：文档头 + 全部版本。 */
    KbDocDtos.DocDetail detail(long docId);

    /** 新建文档（还没有版本）。 */
    long create(KbDocDtos.DocumentForm form, Long operatorId);

    /** 上传凭证：前端直传对象存储，再调 {@link #createVersion}。 */
    KbDocDtos.UploadCredentialVo uploadCredential(long docId, String fileName, long sizeBytes, Long operatorId);

    /** 由已上传的对象建一个 DRAFT 版本。 */
    KbDocDtos.VersionRow createVersion(long docId, KbDocDtos.VersionForm form, Long operatorId);

    /** 解析（覆盖块序列，parsed_revision +1）。 */
    KbDocDtos.PreviewVo parse(long docId, int docVersion, Long operatorId);

    /** 解析预览（分页 + 关键词过滤）。 */
    KbDocDtos.PreviewVo preview(long docId, int docVersion, int offset, int limit, String keyword);

    /** 块级修订（L2/L3 不允许动医学关键信息）。 */
    KbDocDtos.EditResult editBlocks(long docId, int docVersion, KbDocDtos.EditForm form, Long operatorId);

    /** 切片预览（发布前最后一眼检索单元）。 */
    KbDocDtos.ChunkPreviewVo chunkPreview(long docId, int docVersion, int limit);

    /** DRAFT → IN_REVIEW。 */
    KbDocDtos.VersionRow submit(long docId, int docVersion, Long operatorId);

    /** 审阅：approve=true 发布并投递索引任务；false 驳回。 */
    KbDocDtos.VersionRow review(long docId, int docVersion, KbDocDtos.ReviewForm form, Long operatorId);

    /**
     * 待我审：所有 {@code IN_REVIEW} 的版本，按提交时间正序，<b>排除自己提交的</b>。
     *
     * <p>「排除自己」放在 SQL 而不是取回内存再过滤——队列要分页，
     * 内存过滤会让同一页码在不同提交人之间漂移。
     */
    ReviewQueue pendingReviews(Long operatorId, int pageNum, int pageSize);

    /**
     * 删除草稿（只允许"还没进入审阅"的文档）。
     *
     * <p>为什么需要它：上传是两步（建文档 → 直传 → 建版本），中间任何一步失败都会留下"空壳文档"。
     * 没有删除入口时，运营只能靠后台改库收拾，或者让一个永远没版本的文档挂在列表里。</p>
     *
     * <p>放开条件刻意很窄：只要有版本处于 {@code IN_REVIEW} 或 {@code PUBLISHED} 就拒绝（409）——
     * 已提交审阅的内容属于医生的在办事项，已发布的内容属于线上检索面，都不能被运营一句话删掉；
     * 要删先驳回或下架。删除是软删（{@code is_deleted=1}），删除前会把 {@code doc_code} 改名释放唯一键。</p>
     */
    void deleteDraft(long docId, Long operatorId);
    /** 下架：PUBLISHED → ARCHIVED 并清理向量。 */
    KbDocDtos.VersionRow archive(long docId, int docVersion, Long operatorId);

    /**
     * 改受众（{@code USER} / {@code DOCTOR} / {@code BOTH}）。
     *
     * <p>三点语义要记住：</p>
     * <ol>
     *   <li>受众是<b>文档级</b>的，不随版本走——同一文档不同版本可见性不一致，检索时就是"时而查得到时而查不到"；</li>
     *   <li>改这一列<b>不需要重建索引</b>：PG 里没有受众信息，过滤发生在检索回源的那条 SQL 上；</li>
     *   <li>已发布的文档改成 {@code DOCTOR} 后，用户侧<b>立刻查不到</b>——这是预期行为，不是故障。</li>
     * </ol>
     */
    KbDocDtos.DocRow changeAudience(long docId, KbDocDtos.AudienceForm form, Long operatorId);

    /** 列表结果（本模块自带一个最小分页壳，避免把 IPage 依赖漏到 Controller 之外）。 */
    record KbDocPage(int pageNum, int pageSize, long total, List<KbDocDtos.DocRow> records) {
    }

    /** 待审队列（同上，最小分页壳）。 */
    record ReviewQueue(int pageNum, int pageSize, long total, List<KbPendingReviewRow> records) {
    }
}
