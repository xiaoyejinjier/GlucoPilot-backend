package com.threadfit.glucopilot.ai.business.kb.vector;

import java.util.Arrays;

/**
 * 一条待写入向量索引的记录：<b>只带检索需要的元数据</b>。
 *
 * <p>没有正文、没有审核状态、没有文档标题——那些都在 MySQL。这张表存在的唯一理由是
 * "按向量找 chunk_id"，找到之后回 MySQL 取正文并复核状态（下架要立刻生效，
 * 不能等索引重建）。把正文抄进 PG 会造出第二个真相源，也会把用户/医学内容复制到另一个库。</p>
 *
 * @param chunkId    MySQL {@code kb_chunk.id}，引用稳定（同一段正文重切会复用同一个 id）
 * @param docId      文档 id，用于按文档整体清理
 * @param docVersion 文档版本号，用于排查"这条向量是哪一版正文算出来的"
 * @param category   {@code MEDICAL} / {@code PRODUCT}，冗余进 PG 是为了在向量库侧先粗筛
 * @param embedding  归一化前的原始向量；维度必须等于配置的 {@code ai.kb.embed.dim}
 */
public record KbVector(long chunkId, long docId, int docVersion, String category, float[] embedding) {

    public KbVector {
        if (chunkId <= 0) {
            throw new IllegalArgumentException("chunkId 必须为正数：" + chunkId);
        }
        if (docId <= 0) {
            throw new IllegalArgumentException("docId 必须为正数：" + docId);
        }
        if (category == null || category.isBlank()) {
            throw new IllegalArgumentException("category 不能为空");
        }
        if (embedding == null || embedding.length == 0) {
            throw new IllegalArgumentException("embedding 不能为空");
        }
    }

    /**
     * 向量维度（即 {@code embedding.length}）。
     * @return 维度
     */
    public int dim() {
        return embedding.length;
    }

    @Override
    /** {@inheritDoc} */
    public String toString() {
        // 不打印向量本身：一条 1024 维向量打进日志是几千字符的噪声
        return "KbVector[chunkId=" + chunkId + ", docId=" + docId
                + ", docVersion=" + docVersion + ", category=" + category + ", dim=" + dim() + "]";
    }

    @Override
    /**
     * {@inheritDoc}
     * @param o 单个块对象
     */
    public boolean equals(Object o) {
        return o instanceof KbVector other
                && chunkId == other.chunkId
                && docId == other.docId
                && docVersion == other.docVersion
                && category.equals(other.category)
                && Arrays.equals(embedding, other.embedding);
    }

    @Override
    /** {@inheritDoc} */
    public int hashCode() {
        int result = Long.hashCode(chunkId);
        result = 31 * result + Long.hashCode(docId);
        result = 31 * result + Integer.hashCode(docVersion);
        result = 31 * result + category.hashCode();
        result = 31 * result + Arrays.hashCode(embedding);
        return result;
    }
}
