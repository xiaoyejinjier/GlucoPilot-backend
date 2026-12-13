package com.threadfit.glucopilot.ai.business.kb.eval.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 知识库评测批次（{@code kb_eval_run}）。
 *
 * <p>一次「同一套配置跑一遍全部用例」就是一行。为什么坚持落库而不是打日志：
 * 调切片参数、换 embedding 模型之后，唯一能回答"变好了还是变坏了"的就是两轮数字的对比；
 * 日志会被轮转，数字不会。
 */
@Data
@TableName("kb_eval_run")
    /**
     * <p>一次评测运行：用例数、块数、四个指标、状态与起止时间。</p>
     * <p>四个指标的分母口径不同：{@code recall5} 按题算、{@code citation_acc} 按片段算、
     * {@code unsupported} 按"有越界片段的题 / 有白名单的题"算、{@code mrr} 按名次算。
     * 看指标时必须同时看"该配置的上限"（同文档 ≤2 块 / topK），否则会把结构上限当成质量问题——
     * 例如 topK=5 且白名单只有 1 篇时，{@code citation_acc} 最高只能到 2/5、{@code unsupported} 必然 100%，
     * 所以它旁边还有一列只看第一名的 {@code top1_unsupported}。</p>
     */
public class KbEvalRun {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 如 20261207-1530-k5-rrf，人工可读且唯一。 */
    private String runCode;

    private String embedModel;

    /** {"topK":5} —— 只记影响结果的配置，其余配置在代码里是常量。 */
    private String chunkConfig;

    /**
     * 这一轮返回几条结果（与 {@code chunk_config.topK} 同源，V127 提成独立列）。
     *
     * <p>提列的原因不是冗余，而是可比较：评测的意义在于两轮对比，topK 是最常调的旋钮，
     * 埋在 JSON 里列表页既不能排序也不能筛选。</p>
     */
    private Integer topK;

    /**
     * 这一轮有没有开重排：1 开 / 0 关 / {@code null} 未知（V128 之前的历史批次）。
     *
     * <p>为什么要记：重排是收益最明显也最贵的旋钮（MRR 0.9120 → 0.9676，代价每题 +1~2s），
     * 而同一套配置连跑两轮 MRR 本身就会浮动 0.02~0.03。不记这个字段，
     * 两轮之间的差值就无法归因到"开关重排"还是"模型抖动"。</p>
     */
    private Integer rerankEnabled;

    /**
     * 送进重排提示词的候选条数（关重排时为 {@code null}）。
     *
     * <p>它决定重排器有多少可换的项：候选 12 → topK 5 才有意义；
     * 若候选只取 5，重排等于在最终结果内部互换顺序，收益会明显变小。</p>
     */
    private Integer rerankCandidates;

    /** 跑这一轮时库内已就绪的向量块数（口径，便于解释两轮差异）。 */
    private Integer chunkCount;

    private Integer caseCount;

    /**
     * 本轮跑的是哪个用例集版本（{@code kb_eval_case_set.version}）。
     *
     * <p>有了它，「v3 比 v2 掉 3 个点」才可能是同一口径的对比；没有它，改过题的两轮只能当两件不同的事。
     */
    private Integer caseSetVersion;

    /** 命中率（Recall@5）：有相关块进前 5 的用例占比。 */
    private BigDecimal recall5;

    /** 平均倒数名次（MRR）：1/首个命中名次 的均值。 */
    private BigDecimal mrr;

    /** 引用准确率：返回片段中属于允许集合的比例（衡量"引对"而不是"引到"）。 */
    private BigDecimal citationAcc;

    /** 无依据引用率：出现越界文档引用的用例占比。 */
    private BigDecimal unsupported;

    /**
     * 首位越界率：返回的第一条片段不在白名单内的题占比（只统计有白名单的题）。
     *
     * <p>与 {@link #unsupported} 的区别是"只看第一名"。旧口径在 topK=5 + 每文档 ≤2 条的配置下
     * 恒为 100%（5 条里最多 2 条能来自白名单），量不出好坏；这一列才回答"排在最前面的那条引对了吗"。</p>
     */
    private BigDecimal top1Unsupported;

    /** 检索精确率：返回片段中落在「可接受集合」内的比例（与旧 {@code citationAcc} 同分母）。 */
    private BigDecimal retrievalPrecision;

    /** 引用召回率：可答用例中「必需证据被 topK 覆盖」的占比。 */
    private BigDecimal citationRecall;

    /** 正确归因率（代理口径）：必需证据齐且每个必需文档都被引用；逐句判定见后续批次。 */
    private BigDecimal casProxy;

    /** 越界应答率：不可答用例中仍给出实质答案的占比（真正的"越界率"）。 */
    private BigDecimal overAnswerRate;

    /** 过度拒答率：可答用例中拒答/无引用的占比。 */
    private BigDecimal overRefusalRate;

    /**
     * 块级召回@topK：有块级标注的可答题里，topK 命中任一 grade≥1 块的占比。
     *
     * <p>这是"文档进了但关键段没进"的直接度量。分母只算<b>有标注</b>的题：
     * 没标注的题不知道哪些块算对，混进分母只会稀释数字。
     */
    private BigDecimal chunkRecall5;

    /** 块级 nDCG@topK 平均值（gain=2^grade−1，折扣 log2(i+2)）；分母同 {@link #labeledCases}。 */
    private BigDecimal ndcg5;

    /** 块级精确率：topK 里 grade≥1 块的平均占比。 */
    private BigDecimal chunkPrecision;

    /** 本轮有块级标注的可答题数（块级三指标的分母）。 */
    private Integer labeledCases;

    /** 本轮用到的块级标注集版本（取已标注用例的最大 {@code chunkLabelVersion}），用于解释两轮之间"标注改过没有"。 */
    private Integer chunkLabelVersion;

    /**
     * 作答模式：0=只测检索（不调模型，历史批次的默认值），1=回答模式（逐例生成答案并判定）。
     *
     * <p>必须随批次留档：同一套用例，两种模式的数字不可横向比较（回答模式的成本、耗时、
     * 指标含义都不同），没有这一列就成了「同一张表里混着两种实验」。</p>
     */
    private Integer answerMode;

    /** RUNNING / DONE / FAILED。 */
    private String status;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    private Long createdBy;
}
