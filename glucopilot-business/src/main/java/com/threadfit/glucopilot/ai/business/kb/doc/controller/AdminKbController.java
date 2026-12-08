package com.threadfit.glucopilot.ai.business.kb.doc.controller;

import com.threadfit.glucopilot.ai.business.kb.doc.dto.KbDocDtos;
import com.threadfit.glucopilot.ai.business.kb.doc.service.KbDocumentService;
import com.threadfit.glucopilot.ai.business.kb.index.dto.KbIndexTaskView;
import com.threadfit.glucopilot.ai.business.kb.index.service.KbIndexTaskService;
import com.threadfit.glucopilot.common.api.ApiResponse;
import com.ruoyi.common.utils.SecurityUtils;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import lombok.RequiredArgsConstructor;

/**
 * 管理端「AI 知识库」（最小闭环：上传 → 解析预览 → 提交 → 审阅 → 发布入库）。
 *
 * <h2>三个权限点为什么这样切</h2>
 * <ul>
 *   <li>{@code ai:kb:view}：看列表与预览——只读，能看到原文与医学表述，但改不了；</li>
 *   <li>{@code ai:kb:manage}：建文档、传版本、解析、块级修订、提交——"写内容"；</li>
 *   <li>{@code ai:kb:admin}：通过/驳回/发布/下架——"决定对外可见"。这一档不给运营，
 *       因为发布是唯一让内容进入检索面的动作。</li>
 * </ul>
 * 权限点只回答"你有没有资格做这个动作"；"提交人 ≠ 审阅人"是业务约束，在服务层校验，
 * 两者正交，谁也替代不了谁。
 *
 * <h2>为什么上传是两步（凭证 + 建版本）</h2>
 * 30MB 的 PDF 不走应用进程：前端拿预签名 URL 直传对象存储，再把 {@code storageKey} 交回来。
 * 这样应用只做"校验对象存在 + 算 sha256 + 建版本行"，不需要为上传配置 multipart 上限与临时目录。
 */
@RestController
@RequestMapping("/admin/v1/ai/kb/docs")
@ConditionalOnProperty(prefix = "ai.kb", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class AdminKbController {

    private final KbDocumentService service;

    private final KbIndexTaskService indexTaskService;

    @GetMapping
    @PreAuthorize("@ss.hasPermi('ai:kb:view')")
    public ApiResponse<KbDocumentService.KbDocPage> list(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String riskLevel,
            @RequestParam(required = false) String reviewState,
            @RequestParam(required = false) String audience,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(service.list(category, riskLevel, reviewState, audience, keyword, pageNum,
                pageSize));
    }

    /**
     * 改受众（USER / DOCTOR / BOTH）。
     *
     * <p>用 {@code ai:kb:admin} 而不是 {@code ai:kb:manage}：改受众直接改变"谁能检索到"，
     * 与发布同级；而且它<b>不需要重建索引</b>（受众不进向量库，过滤在检索回源 SQL 上），
     * 所以这个接口是即时生效的。</p>
     */
    @PostMapping("/{docId}/audience")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    public ApiResponse<KbDocDtos.DocRow> changeAudience(@PathVariable long docId,
                                                        @RequestBody KbDocDtos.AudienceForm form) {
        return ApiResponse.ok(service.changeAudience(docId, form, SecurityUtils.getUserId()));
    }

    @PostMapping
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    public ApiResponse<Long> create(@RequestBody KbDocDtos.DocumentForm form) {
        return ApiResponse.ok(service.create(form, SecurityUtils.getUserId()));
    }

    @GetMapping("/{docId}")
    @PreAuthorize("@ss.hasPermi('ai:kb:view')")
    public ApiResponse<KbDocDtos.DocDetail> detail(@PathVariable long docId) {
        return ApiResponse.ok(service.detail(docId));
    }

    @PostMapping("/{docId}/upload-credential")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    public ApiResponse<KbDocDtos.UploadCredentialVo> uploadCredential(
            @PathVariable long docId,
            @RequestParam String fileName,
            @RequestParam long sizeBytes) {
        return ApiResponse.ok(service.uploadCredential(docId, fileName, sizeBytes, SecurityUtils.getUserId()));
    }

    @PostMapping("/{docId}/versions")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    public ApiResponse<KbDocDtos.VersionRow> createVersion(@PathVariable long docId,
                                                           @RequestBody KbDocDtos.VersionForm form) {
        return ApiResponse.ok(service.createVersion(docId, form, SecurityUtils.getUserId()));
    }

    @PostMapping("/{docId}/versions/{docVersion}/parse")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    public ApiResponse<KbDocDtos.PreviewVo> parse(@PathVariable long docId, @PathVariable int docVersion) {
        return ApiResponse.ok(service.parse(docId, docVersion, SecurityUtils.getUserId()));
    }

    @GetMapping("/{docId}/versions/{docVersion}/parse/preview")
    @PreAuthorize("@ss.hasPermi('ai:kb:view')")
    public ApiResponse<KbDocDtos.PreviewVo> preview(@PathVariable long docId,
                                                    @PathVariable int docVersion,
                                                    @RequestParam(defaultValue = "0") int offset,
                                                    @RequestParam(defaultValue = "50") int limit,
                                                    @RequestParam(required = false) String q) {
        return ApiResponse.ok(service.preview(docId, docVersion, offset, limit, q));
    }

    @PutMapping("/{docId}/versions/{docVersion}/block-edits")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    public ApiResponse<KbDocDtos.EditResult> editBlocks(@PathVariable long docId,
                                                        @PathVariable int docVersion,
                                                        @RequestBody KbDocDtos.EditForm form) {
        return ApiResponse.ok(service.editBlocks(docId, docVersion, form, SecurityUtils.getUserId()));
    }

    @GetMapping("/{docId}/versions/{docVersion}/chunks/preview")
    @PreAuthorize("@ss.hasPermi('ai:kb:view')")
    public ApiResponse<KbDocDtos.ChunkPreviewVo> chunkPreview(@PathVariable long docId,
                                                              @PathVariable int docVersion,
                                                              @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.chunkPreview(docId, docVersion, limit));
    }

    @PostMapping("/{docId}/versions/{docVersion}/submit")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    public ApiResponse<KbDocDtos.VersionRow> submit(@PathVariable long docId, @PathVariable int docVersion) {
        return ApiResponse.ok(service.submit(docId, docVersion, SecurityUtils.getUserId()));
    }

    @PostMapping("/{docId}/versions/{docVersion}/review")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    public ApiResponse<KbDocDtos.VersionRow> review(@PathVariable long docId,
                                                    @PathVariable int docVersion,
                                                    @RequestBody KbDocDtos.ReviewForm form) {
        return ApiResponse.ok(service.review(docId, docVersion, form, SecurityUtils.getUserId()));
    }

    @PostMapping("/{docId}/versions/{docVersion}/archive")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    public ApiResponse<KbDocDtos.VersionRow> archive(@PathVariable long docId, @PathVariable int docVersion) {
        return ApiResponse.ok(service.archive(docId, docVersion, SecurityUtils.getUserId()));
    }

    /**
     * 删除草稿（收拾"上传到一半就断了"的空壳文档）。
     *
     * <p>权限用 {@code ai:kb:manage}（写权限，运营自己的活）而不是 {@code ai:kb:admin}：
     * 删的只是没有版本、或只有草稿版本的文档，不触碰任何已提交审阅/已发布的内容——
     * 后者由服务层用 409 挡住，不需要额外权限点。</p>
     */
    @DeleteMapping("/{docId}")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    public ApiResponse<Void> deleteDraft(@PathVariable long docId) {
        service.deleteDraft(docId, SecurityUtils.getUserId());
        return ApiResponse.ok(null);
    }

    /**
     * 待我审：只返回 {@code IN_REVIEW} 且不是自己提交的版本。
     *
     * <p>单独挂在 {@code /reviews/pending} 而不是 {@code /docs?reviewState=IN_REVIEW}：
     * 前者是"审阅者的工作队列"（跨文档、按提交时间排、排除自己），后者是"文档列表的一个筛选"。
     * 两者排序与语义都不同，混在一个接口里会让前端只能拿全量再自己过滤。
     */
    @GetMapping("/reviews/pending")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    public ApiResponse<KbDocumentService.ReviewQueue> pendingReviews(
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(service.pendingReviews(SecurityUtils.getUserId(), pageNum, pageSize));
    }

    /**
     * 某篇文档的索引任务历史（新的在前）。
     *
     * <p>权限用 {@code ai:kb:view}：这是只读的排障信息，运营看到"上次失败在 embedding 限流"
     * 才能判断该等一会儿还是该找人；把它藏到 admin 只会让人来问你。</p>
     */
    @GetMapping("/{docId}/index-tasks")
    @PreAuthorize("@ss.hasPermi('ai:kb:view')")
    public ApiResponse<List<KbIndexTaskView>> indexTasks(@PathVariable long docId,
                                                        @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(indexTaskService.recentTasks(docId, limit));
    }

    /**
     * 重建某个已发布版本的索引（新建任务行，不重置旧行）。
     *
     * <p>权限用 {@code ai:kb:manage}：它不改内容、不改可见性，只是"让这篇重新进一次向量库"，
     * 属于运营自己的活。真正需要 admin 的是"决定对外可见"（发布/下架）。</p>
     *
     * @return 新任务的 id（前端据此刷新任务列表）
     */
    @PostMapping("/{docId}/versions/{docVersion}/reindex")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    public ApiResponse<Long> reindex(@PathVariable long docId, @PathVariable int docVersion) {
        return ApiResponse.ok(indexTaskService.reindex(docId, docVersion, SecurityUtils.getUserId()));
    }
}
