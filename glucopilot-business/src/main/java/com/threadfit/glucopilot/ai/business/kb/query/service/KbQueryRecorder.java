package com.threadfit.glucopilot.ai.business.kb.query.service;

import com.threadfit.glucopilot.ai.business.kb.query.dto.KbQueryRecord;

/**
 * 把一次检索落进 {@code kb_query_log}。
 *
 * <h2>为什么是"同步写、失败只 WARN"</h2>
 * 一次单语句 insert &lt; 1ms，但它是<b>唯一</b>能回答「这次为什么没命中」的原料——丢了无法重建。
 * 所以不像 {@code AiCallRecorder} 那样走有界队列（满了丢），也不进事务（检索本来就不在事务里）。
 * 代价是：库挂了会让检索慢一点点，这一点由实现里的 try/catch 兜住，绝不因为审计失败而让检索失败。
 *
 * <h2>为什么不在这里做查询改写、也不重试</h2>
 * 记录器只负责"记"，改写属于检索链路（{@code KB_REWRITE} 场景），重试属于 MQ/补扫。
 * 职责一旦混进来，审计行就会开始影响回答。
 */
public interface KbQueryRecorder {

    /** 记录一次检索；实现必须自己吞掉异常（调用方在工具链路里，不能因为审计失败而失败）。 */
    void record(KbQueryRecord record);
}
