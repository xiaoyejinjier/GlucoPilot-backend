package com.threadfit.glucopilot.ai.business.kb.retrieve.dto;

import java.util.List;

/**
 * 一次检索的结果。
 *
 * @param passages     已排序、已过回源校验的命中（可能为空：知识库里确实没有）
 * @param lexicalHits  词法召回的条数（排查"为什么没命中"时先看这个）
 * @param vectorHits   向量召回的条数
 * @param degraded     向量那条路是否降级（没配向量模型 / PG 不可用 / 调 embedding 失败）
 * @param fusedIds     融合后、截断前的 chunk_id 顺序（≤20）——落审计用，见 {@code kb_query_log.fused_ids}
 *                     <p>为什么要把"没进最终结果"的候选也带出来：{@code selected_ids} 只有 3~5 个，
 *                     光看它无法回答"明明命中了为什么不给模型"（多半是被「同文档 ≤2 块」或类目过滤裁掉）。
 * @param topScore     融合后的最高分，没有候选时为 0
 *                     <p>只在<b>同一次</b>检索内可比（RRF 分跨查询不可比，所以审计表里它只用于纵向观察，
 *                     不参与任何阈值判断）。
 * @param latencyMs    检索本体耗时（毫秒，不含落审计）
 * @param note         给模型看的一句话说明（空结果时告诉它"没收录"而不是让它硬编）
 * @param droppedLowScore 被相关性下限筛掉的候选条数
 *                     <p>为什么单独计数而不是只记日志：{@code hit=0} 有两种完全不同的成因——
 *                     "库里确实没有"与"召回了但都不相关"。前者要补内容，后者要调阈值或加 reranker，
 *                     不做区分就会一直往错的方向补文档。</p>
 */
public record KbRetrieveResult(List<KbPassage> passages,
                               int lexicalHits,
                               int vectorHits,
                               boolean degraded,
                               List<Long> fusedIds,
                               double topScore,
                               long latencyMs,
                               String note,
                               int droppedLowScore) {

    /**
     * 构造一个空结果并带上"为什么没有"的话术（"知识库未收录"之类）。
     * @param note 给用户看的说明
     * @return 空结果
     * @param note 备注（写给运营/医生看的说明，进审计或返回体）
     */
    public static KbRetrieveResult empty(String note) {
        return new KbRetrieveResult(List.of(), 0, 0, false, List.of(), 0.0, 0L, note, 0);
    }

    /**
     * 是否没有任何片段。
     * @return 片段列表为空时为 true
     */
    public boolean isEmpty() {
        return passages.isEmpty();
    }
}
