package com.threadfit.glucopilot.ai.business.kb.retrieve.service;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;

import java.util.List;

/**
 * 重排器：把「已经过初筛的候选片段」按与问题的相关程度重新排序。
 *
 * <p>为什么需要它：词法（ngram）+ 向量两路召回各自只看一个侧面，RRF 融合只用到「名次」，
 * 所以融合结果里经常出现「同一篇文档的两块都在，但更该先读的那块排在后面」——
 * 评测里表现为 citationAcc 已经顶到上限、MRR 却卡在 0.95（有 2/20 题首个命中排第 2）。
 * 重排是唯一能改善「名次」而不用堆更多候选的手段。</p>
 *
 * <h2>契约</h2>
 * <ul>
 *   <li>只重排，不新增、不删除候选：返回的列表必须是入参的重排/子集，不能出现入参里没有的片段。
 *       调用方会再用「同文档限额 + topK」裁剪，所以这里返回几条不等于最终注入几条。</li>
 *   <li>任何异常都必须<b>原样返回入参顺序</b>——重排是锦上添花，不能因为它把本来能答的问题变成查不到。</li>
 *   <li>{@link #available()} 为 {@code false} 时调用方跳过整段逻辑（不产生任何模型调用）。</li>
 * </ul>
 */
public interface KbReranker {

    /** 是否可用（开关打开且底模在）。 */
    boolean available();

    /**
     * 按与 {@code query} 的相关度重排候选。
     *
     * @param query      用户问题（已过指代改写，可能为空——为空时直接返回原顺序）
     * @param candidates 初筛后的候选，顺序为 RRF 融合分降序；可能只有 1 条
     * @return 重排后的候选（通常是全集，允许更短）
     */
    List<KbPassage> rerank(String query, List<KbPassage> candidates);

    /** 空实现：{@link #available()} 恒 {@code false}。单测与关闭场景用它，避免到处判空。 */
    static KbReranker none() {
        return new KbReranker() {
            @Override
            /** {@inheritDoc} */
            public boolean available() {
                return false;
            }

            @Override
            /**
             * {@inheritDoc}
             * @param query 检索问句或 SQL 条件（按方法说明）
             * @param candidates 候选片段（已融合排序前的候选集）
             */
            public List<KbPassage> rerank(String query, List<KbPassage> candidates) {
                return candidates;
            }
        };
    }
}
