package com.threadfit.glucopilot.ai.business.kb.doc.controller;

import com.threadfit.glucopilot.ai.business.kb.doc.dto.KbDocDtos;
import com.threadfit.glucopilot.ai.business.kb.doc.service.KbDocumentService;
import com.threadfit.glucopilot.ai.business.kb.index.dto.KbIndexTaskView;
import com.threadfit.glucopilot.ai.business.kb.index.service.KbIndexTaskService;
import com.threadfit.glucopilot.common.api.ApiResponse;
import com.ruoyi.common.utils.SecurityUtils;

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
@RequiredArgsConstructor
    /**
     * <p>知识库管理端接口：文档、版本、解析预览、块级修订、审阅、发布与索引任务。</p>
     * <p>这一层只做三件事：取当前操作人（{@code SecurityUtils.getUserId()}）、按权限点分流、把结果包成
     * {@link ApiResponse}。业务规则（状态机、谁能改、谁能审）全部在
     * {@link KbDocumentService} 里，不在这里重写一遍——否则同一规则会出现两份，改一处漏一处。</p>
     * <p>权限点分三档：{@code ai:kb:view} 只读（列表/详情/预览/切片预览/任务历史），
     * {@code ai:kb:manage} 写作（建文档/传版本/解析/块编辑/提交/重建索引），
     * {@code ai:kb:admin} 终审（通过/驳回/下架/待审队列）。</p>
     * <p>为什么上传走"取凭证再直传"：文件可能几十 MB，走应用进程中转会占用线程与堆；
     * 凭证由 {@link KbDocumentService#uploadCredential} 生成，服务端只校验结果（大小与 sha256）。</p>
     */
public class AdminKbController {

    private final KbDocumentService service;

    private final KbIndexTaskService indexTaskService;

    @GetMapping
    @PreAuthorize("@ss.hasPermi('ai:kb:view')")
    /**
     * 分页查询文档列表。
     * @param category 类目（MEDICAL / PRODUCT），空则不限
     * @param riskLevel 风险级别（L1 / L2 / L3），空则不限
     * @param reviewState 按"最新版本"的审阅状态过滤，空则不限
     * @param audience 按受众（USER / DOCTOR）过滤，空则不限
     * @param keyword 编码或标题的模糊关键词，空则不限
     * @param pageNum 页码，从 1 开始
     * @param pageSize 每页条数
     * @return 分页结果，{@code records} 里每行带上最新版本的状态、版本号与切片数
     */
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
    /**
     * 修改文档受众（用户可见 / 医生可见）。
     * @param docId 文档主键
     * @param form 只含 {@code audience} 的表单
     * @return 更新后的文档行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param form 请求体（字段校验见 DTO 上的注解）
     */
    public ApiResponse<KbDocDtos.DocRow> changeAudience(@PathVariable long docId,
                                                        @RequestBody KbDocDtos.AudienceForm form) {
        return ApiResponse.ok(service.changeAudience(docId, form, SecurityUtils.getUserId()));
    }

    @PostMapping
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    /**
     * 新建知识库文档（此时还没有任何版本，正文在 {@link #uploadCredential} 与
     * {@link #createVersion} 之后才存在）。
     * @param form 编码、标题、类目、风险级别、受众
     * @return 新建文档的主键
     * @param form 请求体（字段校验见 DTO 上的注解）
     */
    public ApiResponse<Long> create(@RequestBody KbDocDtos.DocumentForm form) {
        return ApiResponse.ok(service.create(form, SecurityUtils.getUserId()));
    }

    @GetMapping("/{docId}")
    @PreAuthorize("@ss.hasPermi('ai:kb:view')")
    /**
     * 查询文档详情，含编码、标题、类目、风险、受众与最新版本摘要。
     * @param docId 文档主键
     * @return 文档详情
     * @param docId 文档 ID（`kb_doc.id`）
     */
    public ApiResponse<KbDocDtos.DocDetail> detail(@PathVariable long docId) {
        return ApiResponse.ok(service.detail(docId));
    }

    @PostMapping("/{docId}/upload-credential")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    /**
     * 申请一次文件直传凭证：服务端只生成 storageKey 与一次性上传地址，不接收文件字节。
     * @param docId 文档主键
     * @param fileName 原始文件名，用于取扩展名并校验是否受支持
     * @param sizeBytes 客户端声明的字节数，用于提前拦截超大文件（创建版本时会再校验一次实际大小）
     * @return 一次性上传凭证（含 storageKey、上传地址、有效期）
     * @param docId 文档 ID（`kb_doc.id`）
     * @param fileName 原始文件名（用于判定格式与展示，不做路径拼接）
     * @param sizeBytes 字节数（客户端声明值，服务端会与存储实际大小比对）
     */
    public ApiResponse<KbDocDtos.UploadCredentialVo> uploadCredential(
            @PathVariable long docId,
            @RequestParam String fileName,
            @RequestParam long sizeBytes) {
        return ApiResponse.ok(service.uploadCredential(docId, fileName, sizeBytes, SecurityUtils.getUserId()));
    }

    @PostMapping("/{docId}/versions")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    /**
     * 登记一个已有文件为文档的新版本（文件应已按凭证直传完成）。
     * @param docId 文档主键
     * @param form 存储键、文件名、版本标签
     * @return 新建的版本行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param form 请求体（字段校验见 DTO 上的注解）
     */
    public ApiResponse<KbDocDtos.VersionRow> createVersion(@PathVariable long docId,
                                                           @RequestBody KbDocDtos.VersionForm form) {
        return ApiResponse.ok(service.createVersion(docId, form, SecurityUtils.getUserId()));
    }

    @PostMapping("/{docId}/versions/{docVersion}/parse")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    /**
     * 解析指定版本：把原文读进来、交给解析器转成块序列，并把结果落库供后续预览与切片使用。
     * @param docId 文档主键
     * @param docVersion 版本号
     * @return 解析预览（统计、警告、块列表）
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     */
    public ApiResponse<KbDocDtos.PreviewVo> parse(@PathVariable long docId, @PathVariable int docVersion) {
        return ApiResponse.ok(service.parse(docId, docVersion, SecurityUtils.getUserId()));
    }

    @GetMapping("/{docId}/versions/{docVersion}/parse/preview")
    @PreAuthorize("@ss.hasPermi('ai:kb:view')")
    /**
     * 读取已解析的块级预览（支持分页与关键词过滤），不再重复解析原文。
     * @param docId 文档主键
     * @param docVersion 版本号
     * @param offset 起始块下标
     * @param limit 最多返回多少块
     * @param keyword 正文关键词，空则不过滤
     * @return 预览结果，含结构树与块列表
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param offset 偏移量（0 起，用于分页或按字符位置截取）
     * @param limit 返回条数上限（调用方需保证已夹取到合法区间）
     * @param q 问句原文（用户输入，已去除首尾空白）
     */
    public ApiResponse<KbDocDtos.PreviewVo> preview(@PathVariable long docId,
                                                    @PathVariable int docVersion,
                                                    @RequestParam(defaultValue = "0") int offset,
                                                    @RequestParam(defaultValue = "50") int limit,
                                                    @RequestParam(required = false) String q) {
        return ApiResponse.ok(service.preview(docId, docVersion, offset, limit, q));
    }

    @PutMapping("/{docId}/versions/{docVersion}/block-edits")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    /**
     * 对块的批量修订（改正文、改层级、合并、拆分、删除）。
     * <p>服务端会校验 baseRevision 防并发覆盖、校验修订理由、并对 L2/L3 文档做"数字+单位与药名
     * 集合必须不变"的医学文本锁；任何一条不满足即整体失败，不做部分生效。</p>
     * @param docId 文档主键
     * @param docVersion 版本号
     * @param form 修订请求（baseRevision、ops、reason、confirmLargeChange）
     * @return 修订结果（新修订号、改动条数、是否被打回草稿、字数与块数）
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param form 请求体（字段校验见 DTO 上的注解）
     */
    public ApiResponse<KbDocDtos.EditResult> editBlocks(@PathVariable long docId,
                                                        @PathVariable int docVersion,
                                                        @RequestBody KbDocDtos.EditForm form) {
        return ApiResponse.ok(service.editBlocks(docId, docVersion, form, SecurityUtils.getUserId()));
    }

    @GetMapping("/{docId}/versions/{docVersion}/chunks/preview")
    @PreAuthorize("@ss.hasPermi('ai:kb:view')")
    /**
     * 切片预览：按当前块序列试切一遍，让运营在看审阅前就能判断"切得对不对"。
     * @param docId 文档主键
     * @param docVersion 版本号
     * @param limit 最多展示多少块
     * @return 切片列表与 token 汇总
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param limit 返回条数上限（调用方需保证已夹取到合法区间）
     */
    public ApiResponse<KbDocDtos.ChunkPreviewVo> chunkPreview(@PathVariable long docId,
                                                              @PathVariable int docVersion,
                                                              @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.chunkPreview(docId, docVersion, limit));
    }

    @PostMapping("/{docId}/versions/{docVersion}/submit")
    @PreAuthorize("@ss.hasPermi('ai:kb:manage')")
    /**
     * 提交审阅：把草稿从 DRAFT 推到 IN_REVIEW，之后内容冻结，等人复核。
     * @param docId 文档主键
     * @param docVersion 版本号
     * @return 提交后的版本行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     */
    public ApiResponse<KbDocDtos.VersionRow> submit(@PathVariable long docId, @PathVariable int docVersion) {
        return ApiResponse.ok(service.submit(docId, docVersion, SecurityUtils.getUserId()));
    }

    @PostMapping("/{docId}/versions/{docVersion}/review")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    /**
     * 审阅：通过则发布（同时建索引任务、投递 MQ 让索引管道跑起来），驳回则退回草稿并记原因。
     * @param docId 文档主键
     * @param docVersion 版本号
     * @param form 通过/驳回与原因
     * @return 审阅后的版本行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param form 请求体（字段校验见 DTO 上的注解）
     */
    public ApiResponse<KbDocDtos.VersionRow> review(@PathVariable long docId,
                                                    @PathVariable int docVersion,
                                                    @RequestBody KbDocDtos.ReviewForm form) {
        return ApiResponse.ok(service.review(docId, docVersion, form, SecurityUtils.getUserId()));
    }

    @PostMapping("/{docId}/versions/{docVersion}/archive")
    @PreAuthorize("@ss.hasPermi('ai:kb:admin')")
    /**
     * 下架：置为 ARCHIVED 并让检索面立刻失效（PG 侧的向量同步删除，失败只告警不阻断）。
     * @param docId 文档主键
     * @param docVersion 版本号
     * @return 下架后的版本行
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     */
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
    /**
     * 删除草稿文档：只允许在"最新版本仍是草稿"时删除，且会先把编码释放掉（唯一键含删除标记，
     * 不释放会导致同一编码重建失败）。
     * @param docId 文档主键
     * @return 空响应
     * @param docId 文档 ID（`kb_doc.id`）
     */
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
    /**
     * 待审队列：只列出"不是自己提交的" IN_REVIEW 版本，按提交时间升序（先提的先审）。
     * <p>为什么单独一个接口而不是复用文档列表：排序键、排除自己、字段集合三处都不同，
     * 在列表接口上叠参数会让两边都变难读。</p>
     * @param pageNum 页码
     * @param pageSize 每页条数
     * @return 待审分页结果
     * @param pageNum 页码，从 1 起
     * @param pageSize 每页条数
     */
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
    /**
     * 查询某文档的索引任务历史（最近 N 条），用于判断"发布之后到底有没有入库"。
     * @param docId 文档主键
     * @param limit 最多返回多少条，服务端会夹到 [1, 50]
     * @return 任务列表，最新在前
     * @param docId 文档 ID（`kb_doc.id`）
     * @param limit 返回条数上限（调用方需保证已夹取到合法区间）
     */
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
    /**
     * 重建索引：为当前版本新建一条 REINDEX 任务并投递 MQ。
     * <p>为什么必须新建任务行而不是复用旧行：旧行的 error_code、attempt、起止时间都是那一次
     * 执行的证据，复用会把"历史失败"覆盖成"这次成功"。</p>
     * @param docId 文档主键
     * @param docVersion 版本号
     * @return 新建任务的主键
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     */
    public ApiResponse<Long> reindex(@PathVariable long docId, @PathVariable int docVersion) {
        return ApiResponse.ok(indexTaskService.reindex(docId, docVersion, SecurityUtils.getUserId()));
    }
}
