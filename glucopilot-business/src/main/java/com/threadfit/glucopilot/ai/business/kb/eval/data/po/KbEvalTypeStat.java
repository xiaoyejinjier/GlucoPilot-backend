package com.threadfit.glucopilot.ai.business.kb.eval.data.po;

import lombok.Data;

/**
 * <p>{@code kb_eval_case} 的「按题型」聚合行：覆盖矩阵用。</p>
 *
 * <p>题型与可否作答一起分组，是因为「负样本该用哪种题型」本身是设计问题：
 * 越界题应该走 {@code OFF_TOPIC}，缺货题走 {@code UNANSWERABLE}，两者混用会让指标口径失真。</p>
 */
@Data
public class KbEvalTypeStat {

    /** 题型编码（{@code FACT} / {@code NUMERIC} / {@code PROCEDURAL} 等）。 */
    private String caseType;

    /** 1 = 可作答，0 = 负样本。 */
    private Integer answerable;

    /** 条数。 */
    private Long total;
}