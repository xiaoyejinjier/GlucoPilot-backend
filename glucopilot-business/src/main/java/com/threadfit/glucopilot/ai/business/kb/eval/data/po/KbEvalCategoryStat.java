package com.threadfit.glucopilot.ai.business.kb.eval.data.po;

import lombok.Data;

/**
 * <p>{@code kb_eval_case} 的「按类别」聚合行：覆盖矩阵用。</p>
 *
 * <p>一条记录对应一个 {@code category}，把难度分布与负样本数一次算完，
 * 免得为了画一张矩阵表跑四条 SQL。</p>
 */
@Data
public class KbEvalCategoryStat {

    /** 类别编码（{@code MEDICAL} / {@code PRODUCT}）。 */
    private String category;

    /** 该类别启用用例总数。 */
    private Long total;

    /** 难度 1（基础）条数。 */
    private Long difficult1;

    /** 难度 2（中等）条数。 */
    private Long difficult2;

    /** 难度 3（困难）条数。 */
    private Long difficult3;

    /** 负样本（{@code answerable = 0}）条数。 */
    private Long negatives;
}