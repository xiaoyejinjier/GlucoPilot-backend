package com.threadfit.glucopilot.ai.business.kb.query.dto;

import lombok.Data;

/**
 * 「一次检索注入了多少 token」的投影行（给 chat_context 的 kb_passage 分片用）。
 *
 * <p>只取两列：{@code id} 当分片键后缀（一次检索一片，前端能按它回查 kb_query_log），
 * {@code injectedTokens} 当分片 token。不取 query/selected_ids——分片表只存元数据，
 * 把检索词或 chunk 列表抄进 chat_context 等于给用户数据又加一份副本。
 */
@Data
    /**
     * <p>「上下文构成」里一个 {@code kb_passage} 分片的数据行：哪一块、来自哪篇文档、多少 token。</p>
     */
public class KbPassageShardRow {

    /** {@code kb_query_log.id}。 */
    private Long id;

    /**
     * 注入进 prompt 的估算 token 之和。
     *
     * <p>可为 {@code null}：V121 之前写入的历史行没有这一列的值。读方按 0 处理，
     * 而不是把 null 当"没有注入"——区分"没记"与"记为零"是这张表的既有纪律。
     */
    private Integer injectedTokens;
}
