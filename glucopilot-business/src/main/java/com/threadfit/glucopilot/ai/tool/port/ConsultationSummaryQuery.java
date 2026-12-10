package com.threadfit.glucopilot.ai.tool.port;

import java.util.List;

/**
 * 问诊结果摘要查询端口（{@code get_consultation_summaries} 的数据来源）。
 *
 * <p>契约留在 {@code ai}（工具声明自己的入参与返回），实现留在 {@code consultation}
 * ——那里才认识问诊单与摘要表。实现方必须只回<b>当前用户本人</b>的、状态为
 * {@code READY} 的摘要，否则会出现「AI 把别人的问诊结论念给用户听」的越权。</p>
 */
public interface ConsultationSummaryQuery {

    /**
     * 一条给模型看的问诊摘要视图。
     *
     * @param consultationId 问诊标识（仅用于在多次结果间区分，不对外暴露路由）
     * @param topic 问诊主题名（可能为空，实现方退回主题编码）
     * @param chiefComplaint 主诉（模型生成，可能为空）
     * @param summaryText 摘要正文（可能为空；工具层会自行截断）
     * @param generatedAt 生成时间，ISO 字符串（可能为空）
     */
    record Item(
            long consultationId,
            String topic,
            String chiefComplaint,
            String summaryText,
            String generatedAt) {
    }

    /**
     * 按时间倒序返回当前用户本人最近生成的问诊摘要。
     *
     * @param viewer 浏览者用户 id（必须与问诊单的 {@code patient_id} 一致，由实现方校验归属）
     * @param limit 最多返回多少条（调用方已封顶，实现方可再兜底）
     * @return 摘要列表，顺序即生成时间倒序；没有返回空列表而不是 null
     */
    List<Item> list(long viewer, int limit);
}
