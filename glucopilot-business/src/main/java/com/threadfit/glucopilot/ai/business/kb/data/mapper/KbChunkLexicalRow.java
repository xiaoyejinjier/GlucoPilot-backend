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
public class KbChunkLexicalRow {

    private Long chunkId;

    private Long docId;

    private Integer docVersion;

    private Double score;
}
