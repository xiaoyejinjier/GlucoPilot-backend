package com.threadfit.glucopilot.ai.business.kb.eval.data.po;

import lombok.Data;

/**
 * <p>知识库语料聚合行：受众 × 类别 的文档数与块数。</p>
 *
 * <p>评测集的覆盖度不能只看题数：某个类别即使题很多，若库内那块语料本身很薄，
 * 指标也没有代表性。这个行用来把「题库」和「语料」并排放。</p>
 */
@Data
public class KbEvalCorpusStat {

    /** 受众（{@code USER} / {@code DOCTOR} / {@code ALL}）。 */
    private String audience;

    /** 类别（{@code MEDICAL} / {@code PRODUCT}）。 */
    private String category;

    /** 已发布文档数。 */
    private Long docs;

    /** 已发布文档的块数合计。 */
    private Long chunks;
}