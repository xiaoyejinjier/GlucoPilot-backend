package com.threadfit.glucopilot.ai.business.kb.eval.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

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

    /** HUMAN / LLM；本轮全部为 HUMAN（未生成答案，留给人工填 note）。 */
    private String judgedBy;

    private Long score;

    private String note;

    private LocalDateTime gmtCreate;
}
