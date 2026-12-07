package com.threadfit.glucopilot.ai.business.kb.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 知识库检索审计（{@code kb_query_log}，V109）。
 *
 * <h2>为什么不继承 {@code BaseEntity}</h2>
 * 这张表是<b>只追加</b>的审计账本：没有 {@code is_deleted}、没有 {@code updated_by/gmt_modified}，
 * 继承基类会让每条语句自动带 {@code is_deleted = 0} 而报「Unknown column」。
 * 同理也不提供 setter 之外的任何行为——审计行写进去就不该再改。
 *
 * <h2>为什么 {@code fusedIds}/{@code selectedIds} 存 JSON 字符串而不是关联表</h2>
 * 它们只在"排查这一次检索"时被人读，不会被 JOIN；拆表只会多一次写入、少一分可读性。
 * 真正的正文在 {@code kb_chunk}，这里只有 id。
 */
@Data
@TableName("kb_query_log")
    /**
     * <p>一次知识库检索的审计记录：原始问句、改写后的问句、两路命中的 chunkId、
     * 融合与最终选中的 chunkId、耗时、是否降级、注入的 token 数。</p>
     * <p>三处依赖它：<ol>
     *   <li>评测与调参（哪类问题词法/向量各自的表现）；</li>
     *   <li>{@code get_kb_evidence} 的越权边界（只能取本会话检索到过的块）；</li>
     *   <li>「上下文构成」里的 {@code kb_passage} 分片（按 message_id 回查）。</li>
     * </ol></p>
     */
public class KbQueryLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 系统触发（如定时体检）时为空。 */
    private Long userId;

    private Long sessionId;

    /** 触发本次检索的用户消息 id。 */
    private Long messageId;

    /** 用户原话（截断到 500）。 */
    private String rawQuery;

    /** 模型传入的检索词；与 {@link #rawQuery} 相同则不写（留空即"没有改写"）。 */
    private String rewrittenQuery;

    private String category;

    private Integer lexicalHits;

    private Integer vectorHits;

    /** 融合后的 chunk_id 数组（≤20），JSON。 */
    private String fusedIds;

    /** 最终注入模型的 chunk_id 数组（≤5），JSON。 */
    private String selectedIds;

    /** 融合后最高分。只在同一次检索内可比，不参与阈值判断。 */
    private BigDecimal topScore;

    /** 预留：现在恒为 NULL（RRF 分不可比，不设绝对阈值）。 */
    private BigDecimal threshold;

    /** {@code NULL} / {@code VECTOR_DOWN} / {@code LEXICAL_DOWN} / {@code EMPTY}。 */
    private String degraded;

    /** 1=有命中并注入。 */
    private Integer hit;

    /**
     * 被相关性下限筛掉的候选条数。
     *
     * <p>用它区分 {@code hit=0} 的两种成因：{@code >0} 表示「召回到了但都不相关」（该调阈值或上 reranker），
     * {@code =0} 才是「库里确实没有」（该补内容）。</p>
     */
    private Integer droppedLowScore;

    /**
     * 注入进 prompt 的估算 token 之和（V121）。
     *
     * <p>接口契约里的 {@code KbPassage.text} 最多 400 字，所以这里记的是"截断后真正进 prompt 的那部分"，
     * 不是 chunk 全文的 token —— 成本归因要算的是前者。
     */
    private Integer injectedTokens;
    private Integer latencyMs;

    private LocalDateTime gmtCreate;
}
