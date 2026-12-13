package com.threadfit.glucopilot.ai.business.kb.eval.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 知识库评测结果（{@code kb_eval_result}）：一轮一用例一行。
 *
 * <p>{@code answer} 本轮留空——我们只做<b>检索层评测</b>，不调模型生成答案。
 * 原因是生成评测需要裁判（人审或 LLM 裁判），噪声大且贵；而"召回不到"是下游无论怎么
 * 生成都救不回来的硬伤，先把这一层测准，收益最高。人工复核时把答案贴进 note 即可。
 */
@Data
@TableName("kb_eval_result")
    /**
     * <p>一次运行里的一道题：是否命中、首个正确片段的名次、返回的 chunkId 列表。</p>
     * <p>{@code top_ids} 是 JSON 数组。注意本项目全局把 Long 序列化成字符串（避免前端精度丢失），
     * 所以读它<strong>必须按 JSON 解析</strong>，不能按逗号切分后直接 parseLong。</p>
     */
public class KbEvalResult {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long runId;

    private Long caseId;

    /** 1 = 前 topK 里有允许集合内的块。 */
    private Integer hit;

    /** 首个命中的名次（1 开始），未命中为 null。 */
    private Integer hitRank;

    /** 实际返回的 chunk_id 数组（JSON），便于事后复盘。 */
    private String topIds;

    private String answer;

    /** 判定结论：SUPPORTED / REFUSED_OK / REFUSED_WRONG / FABRICATED；只测检索的批次为空。 */
    private String verdict;

    /** 判定理由（模型原文，最多 400 字）；两次交互冲突时写着两边的结论。 */
    private String judgeReason;

    /** 判定用的模型编码。 */
    private String judgeModel;

    /** 判定用的提示词版本（如 {@code kb-eval-judge@v1}）。 */
    private String judgePromptVer;

    /** 判定时间。 */
    private LocalDateTime judgedAt;

    /** HUMAN / LLM；本轮全部为 HUMAN（未生成答案，留给人工填 note）。 */
    private String judgedBy;

    private Long score;

    /**
     * 块级命中：前 topK 里是否有 grade≥1 的标注块（1 是 / 0 否 / NULL 表示这题没有块级标注）。
     *
     * <p>与 {@link #hit}（文档级）分开存：文档进了 top5 而必需的块没进，正是"文档级满分但答不出"的那种情况。
     */
    private Integer chunkHit;

    /** 块级精确率：topK 里 grade≥1 的块占比；没有标注时为 NULL。 */
    private BigDecimal chunkPrecision;

    /** 块级 nDCG@topK（口径见 {@code KbEvalNdCg}）；没有标注时为 NULL。 */
    private BigDecimal ndcg5;

    /** 该题标了几个块：0/NULL 表示没标过，不能当成"标了但没命中"。 */
    private Integer chunkLabels;

    private String note;

    private LocalDateTime gmtCreate;
}
