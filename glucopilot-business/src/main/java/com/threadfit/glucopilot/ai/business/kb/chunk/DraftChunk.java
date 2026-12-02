package com.threadfit.glucopilot.ai.business.kb.chunk;

/**
 * 切片结果（尚未落库）。
 *
 * <h2>为什么带 {@code contentHash} 与 {@code chunkIndex}</h2>
 * {@code contentHash} 是增量索引的地基：同一文档改版后，hash 没变的块可以复用原有
 * {@code chunk_id} 与向量，既省 embedding 费用，也让"引用"不断链（引用指向 chunk_id）。
 * {@code chunkIndex} 则是稳定顺序，便于人工核对"第 3 块是哪里"。
 *
 * @param chunkIndex    文档内的顺序号（从 0 开始）
 * @param headingPath   面包屑（最多 3 层，用 {@code >} 连接），无标题时为空串
 * @param headingLevel  面包屑最深一级的层级（无标题为 0）
 * @param blockFrom     起始块下标（含）
 * @param blockTo       结束块下标（含）
 * @param pageFrom      起始页；无页码概念时为 {@code null}
 * @param pageTo        结束页；无页码概念时为 {@code null}
 * @param content       最终入库文本（含面包屑前缀）
 * @param contentHash   内容指纹（不含 chunkIndex，保证改版后可比对）
 * @param tokenEstimate 估算 token
 * @param charCount     正文字符数（不含面包屑前缀）
 * @param strategy      切片策略
 * @param warning       需要提示运营的情况（如硬切），无则为 {@code null}
 */
public record DraftChunk(
        int chunkIndex,
        String headingPath,
        int headingLevel,
        int blockFrom,
        int blockTo,
        Integer pageFrom,
        Integer pageTo,
        String content,
        String contentHash,
        int tokenEstimate,
        int charCount,
        Strategy strategy,
        String warning) {

    public DraftChunk {
        headingPath = headingPath == null ? "" : headingPath;
        content = content == null ? "" : content;
        strategy = strategy == null ? Strategy.SECTION : strategy;
    }

    /** 是否带有需要提示的问题。 */
    public boolean hasWarning() {
        return warning != null && !warning.isBlank();
    }
}
