package com.threadfit.glucopilot.ai.business.kb.vector;

/**
 * 一条向量检索命中。
 *
 * <p>{@code score} 是<b>余弦相似度</b>（1 = 完全同向），不是距离。两种实现的语义必须一致，
 * 否则同一段代码在单测（进程内）与生产（pgvector）里会给出相反的阈值判断。</p>
 *
 * <p>命中里不含正文：调用方拿 {@code chunkId} 回 MySQL 取正文，同时复核
 * {@code review_state} 与 {@code effective_to}——索引可能比治理状态慢一拍，
 * 这一拍不允许漏出已下架的内容。</p>
 *
 * @param chunkId    MySQL {@code kb_chunk.id}
 * @param docId      文档 id
 * @param docVersion 文档版本号
 * @param category   {@code MEDICAL} / {@code PRODUCT}
 * @param score      余弦相似度，范围 [-1, 1]
 */
public record KbVectorHit(long chunkId, long docId, int docVersion, String category, double score) {
}
