package com.threadfit.glucopilot.ai.business.kb.eval.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 评测用例的块级标注（{@code kb_eval_case_chunk}）：这道题应该由<b>哪几块</b>回答。
 *
 * <p>文档级标注只回答"该引用哪篇文档"，而用户拿到的是 top5 段拼起来的上下文；
 * 文档进了 top5、真正管用的那一段没进，用户照样答不出来（实测 Q-U-09 漏服处理就是这样）。
 * 块级标注把评测的粒度压到"一段话"，才能度量切块与排序这一层。
 *
 * <h2>{@code grade} 只分两档（为什么不再细分）</h2>
 * <ul>
 *   <li>{@code 2} 必需：缺了这块，这个问题就答不全（如"漏服怎么办"的具体补服规则）。</li>
 *   <li>{@code 1} 可替代：能支撑结论即可，与 grade 2 同时出现时排前面更有价值。</li>
 * </ul>
 * <p>不引入 3 档以上，是因为标注一致性会迅速下降：三个人对"稍有帮助（0.5）"的判断很难重合，
 * 而两档 + nDCG 的 gain 映射（{@code 2^grade-1}）已经能表达"必需 > 可替代 > 无关"。
 *
 * <h2>为什么同时存 {@code chunk_id} 与 {@code doc_version}/{@code chunk_index}</h2>
 * 重新切块会让 {@code chunk_id} 变号。评测按 {@code chunk_id} 匹配（一次 IN 查询就够）；
 * 另外两列是给人看的——标注过期时能一眼看出"标的是第 3 版第 7 块"，也方便按版本做失效统计。
 */
@Data
@TableName("kb_eval_case_chunk")
public class KbEvalCaseChunk {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属用例 {@code kb_eval_case.id}。 */
    private Long caseId;

    /** 被标注的块 {@code kb_chunk.id}。重新切块后会变，过期标注由 label-progress 的 stale 计数暴露。 */
    private Long chunkId;

    /** 冗余的文档 ID，便于按文档聚合与回溯。 */
    private Long docId;

    /** 标注时的文档版本。 */
    private Integer docVersion;

    /** 块在文档内的序号。 */
    private Integer chunkIndex;

    /** 2=必需（缺了就答不全）/ 1=可替代（能支撑结论即可）。 */
    private Integer grade;

    /** 标注备注，例如"这一块才是漏服的具体处理"。 */
    private String note;

    /** 标注人（RuoYi user_id）。 */
    private Long labeledBy;

    private LocalDateTime labeledAt;

    private LocalDateTime gmtCreate;
}
