package com.threadfit.glucopilot.ai.business.kb.retrieve.dto;

/**
 * 一条检索命中（已经过回源校验、可以给模型看的形态）。
 *
 * @param docId       文档 id
 * @param docVersion  命中的版本号
 * @param chunkId     命中块 id（{@code kb_chunk.id}，引用与排查都用它）
 * @param title       文档标题
 * @param category    MEDICAL / PRODUCT
 * @param headingPath 面包屑（形如「二甲双胍用药说明 &gt; 用法与剂量」）
 * @param text        正文（已截断，见 {@code truncated}）
 * @param score       融合分（RRF，只用于排序，跨查询不可比）
 * @param truncated   正文是否被截断
 */
public record KbPassage(long docId,
                        Integer docVersion,
                        long chunkId,
                        String title,
                        String category,
                        String headingPath,
                        String text,
                        double score,
                        boolean truncated) {
}
