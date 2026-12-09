package com.threadfit.glucopilot.ai.business.kb.doc.dto;

import com.threadfit.glucopilot.ai.business.kb.parse.ParseStats;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 知识库管理端的请求/响应模型（上传 → 解析预览 → 提交 → 审阅 → 发布）。
 *
 * <h2>为什么请求体都不带 {@code reason} 之外的自由度</h2>
 * 这一层是"运营改内容"的入口，能改的东西越少，审计越好读。所以：
 * 文档只允许改标题/类目/风险级/备注；版本只允许通过"上传新原文"产生；
 * 正文只能通过块级修订（{@link BlockOp}）改——没有整篇保存接口。
 */
public final class KbDocDtos {

    private KbDocDtos() {
    }

    /** 新建文档（版本为空，随后上传原文产生第 1 版）。 */
    public record DocumentForm(String docCode, String category, String title, String riskLevel,
                               String audience, Integer priority, String remark) {
    }

    /**
     * 改受众：{@code audience} 三选一，{@code reason} 必填（≥4 字）。
     *
     * <p>为什么要单独一个表单而不是并进编辑接口：改受众直接改变"谁能检索到"，
     * 属于治理动作，必须单独留痕、单独权限（{@code ai:kb:admin}），
     * 而不是和改标题混在同一条审计里。</p>
     */
    public record AudienceForm(String audience, String reason) {
    }

    /** 列表行：一屏能看全的状态，不返回原文/块序列。 */
    public record DocRow(long id, String docCode, String category, String title, String riskLevel,
                         String audience, Integer priority, Integer latestVersion, String latestState,
                         Integer chunkCount, Integer tokenCount, LocalDateTime updatedAt) {
    }

    /** 详情：文档头 + 全部版本（新→旧）。 */
    public record DocDetail(DocRow doc, String remark, List<VersionRow> versions) {
    }

    /** 版本行：状态 + 解析/切片计数 + 审阅痕迹。 */
    public record VersionRow(int docVersion, String reviewState, String sourceType, String fileType,
                             Long fileSize, Integer chunkCount, Integer tokenCount, Integer parsedRevision,
                             boolean parsed, boolean edited, LocalDateTime submittedAt, LocalDateTime reviewedAt,
                             LocalDateTime publishedAt, String rejectNote, LocalDateTime createdAt) {
    }

    /** 上传凭证：前端拿到后直接 PUT 到对象存储，再把 {@code storageKey} 交给建版本接口。 */
    public record UploadCredentialVo(String storageKey, String uploadUrl, int expireIn) {
    }

    /** 建版本：只接受"已经传上去的对象"。 */
    public record VersionForm(String storageKey, String fileName, String appVersionLabel) {
    }

    /** 解析预览里的一块（{@code text} 是完整正文，长文请用 preview）。 */
    public record BlockVo(int index, String type, Integer level, Integer pageNum, String text, String preview,
                          int charCount, boolean editable, boolean edited) {
    }

    /** 结构树节点：只给标题级块，用于左侧导航。 */
    public record OutlineNode(int level, String text, int pageNum, int blockIndex) {
    }

    /**
     * 解析预览。
     *
     * @param revision 当前 {@code parsed_revision}：块级编辑必须原样带回来做乐观锁
     * @param stats    这次解析的统计（块数随编辑变化，所以每次预览按块现算）
     */
    public record PreviewVo(int revision, boolean edited, LocalDateTime parsedAt, String title, String format,
                            ParseStats stats, List<ParseWarning> warnings, List<BlockVo> blocks, int total,
                            boolean hasMore, List<OutlineNode> outline) {
    }

    /**
     * 一次块级编辑操作。
     *
     * @param op      {@code UPDATE_TEXT} / {@code UPDATE_LEVEL} / {@code MERGE_NEXT} / {@code DELETE_BLOCK} / {@code SPLIT_BLOCK}
     * @param index   目标块下标（解析结果里的下标，不是 chunk 下标）
     * @param level   {@code UPDATE_LEVEL} 用：1–3 为标题级，0 表示"降级为正文"
     * @param splitAt {@code SPLIT_BLOCK} 用：从第几个字符切开
     */
    public record BlockOp(String op, Integer index, String text, Integer level, Integer splitAt) {
    }

    /** 编辑请求：{@code baseRevision} 落后即 409；{@code confirmLargeChange} 对应"总量变化 >30% 需二次确认"。 */
    public record EditForm(Integer baseRevision, List<BlockOp> ops, String reason, Boolean confirmLargeChange) {
    }

    /** 编辑结果：新修订号 + 是否因内容变更被打回草稿。 */
    public record EditResult(int revision, int changed, boolean autoDemoted, int totalChars, int blockCount,
                             String warning) {
    }

    /** 切片预览里的一个块：只给摘要，不给全文（全文去解析预览看）。 */
    /**
     * 一个切片：{@code preview} 是列表用的短摘要，{@code passage} 是完整正文。
     *
     * <p>两者都要给：列表里只用 {@code preview} 才不至于撑爆表格；但"这一块到底检索的是什么"
     * 只有完整正文能回答，审阅/调参时必须能展开看（2026-12-08 用户反馈"切片预览看不到正文"）。</p>
     *
     * @param chunkIndex    切片序号，发布后即 {@code kb_chunk.chunk_index}
     * @param headingPath   所属小节的完整标题路径（如「用法与剂量 > 起始剂量」）
     * @param tokenEstimate 估算 token 数（不调用 tokenizer，按字符数折算）
     * @param charCount     切片正文字符数
     * @param strategy      切分策略：SECTION / SLIDING_WINDOW / TABLE / PARAGRAPH
     * @param preview       列表用短摘要（截到 80 字，超长补省略号）
     * @param passage       完整正文（入库的就是它；超过 4000 字才截断，避免响应体失控）
     */
    public record ChunkVo(int chunkIndex, String headingPath, int tokenEstimate, int charCount, String strategy,
                          String preview, String passage) {
    }

    /** 切片预览：发布前最后一眼"检索单元长什么样"。 */
    public record ChunkPreviewVo(int total, int totalTokens, List<ChunkVo> chunks, String warning) {
    }

    /** 审阅：{@code approve=false} 时 {@code note} 必填（驳回总要说为什么）。 */
    public record ReviewForm(Boolean approve, String note) {
    }
}
