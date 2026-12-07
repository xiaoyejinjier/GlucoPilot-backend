package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import lombok.Data;

/**
 * 词法召回的一行（{@code MATCH ... AGAINST} 的分数）。
 *
 * <p>为什么不直接返回 {@code KbChunk}：MySQL 的全文分数是查询的产物，不是块的属性，
 * 塞进实体等于让实体承载一次查询的临时状态。单独一个瘦行对象，检索层拿分数、再按 id 取正文。
 *
 * <p>与 {@code ChatUsageRow} 同一套路：用 {@code @Data} 的类而不是 {@code Map}，
 * 因为 MySQL 原样返回列名、H2 会转大写，按 Map 取键会在单测与生产之间错位。
 */
@Data
    /**
     * <p>词法检索的中间结果：只含"哪一块 + 分数"，不含正文。</p>
     * <p>为什么用 POJO 而不是 {@code Map}：MySQL 原样返回列名、H2 会转大写，
     * 按 Map 取键在单测与生产之间会错位；分数只可用于排序，不可当阈值（随语料规模缩放）。</p>
     */
public class KbChunkLexicalRow {

    private Long chunkId;

    private Long docId;

    private Integer docVersion;

    private Double score;
}
