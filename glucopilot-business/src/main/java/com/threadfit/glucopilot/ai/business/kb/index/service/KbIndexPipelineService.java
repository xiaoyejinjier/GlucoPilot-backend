package com.threadfit.glucopilot.ai.business.kb.index.service;

import com.threadfit.glucopilot.ai.business.kb.index.dto.KbIndexResult;

/**
 * 离线索引管道：解析 → 切分 → 向量化 → 写库。
 *
 * <h2>为什么它必须是一个业务类，而不是散在 MQ 消费者里</h2>
 * 这五步里只有第 ⑤ 步（写向量 + 置 READY）依赖外部服务，其余全是可以单测的纯逻辑。
 * 散在消费者里意味着：任何一步的失败语义都跟 ack/nack 缠在一起，测试只能起 broker。
 * 收口之后，消费者只做"解码 → 调我 → 按结果 ack/nack"，而我可以被反复调用（幂等）。
 *
 * <h2>两种调用方式</h2>
 * <ul>
 *   <li>事件驱动：{@code KbIndexJobHandler} 收到 {@code KB_INDEX} 后调 {@link #run(long, String)}</li>
 *   <li>补扫：{@code JobReconciler} 找到滞留在 PENDING 的任务后重新投递，走的还是同一条路</li>
 * </ul>
 * 两条路都必须幂等：同一 {@code taskId} 被调两次，第二次应当 {@code SKIPPED}（任务已被领走或已完成）。
 */
public interface KbIndexPipelineService {

    /**
     * 执行一个索引任务。
     *
     * <p>本方法<b>不抛异常</b>：失败一定落成 {@code FAILED} 任务状态 + 返回值里说明原因。
     * 唯一例外是数据库彻底不可用（连任务状态都写不进去），这时让调用方看到运行时异常更诚实。</p>
     *
     * @param taskId  {@code kb_index_task.id}
     * @param trigger 触发来源，只用于日志（{@code event}/{@code reconcile}/{@code manual}）
     */
    KbIndexResult run(long taskId, String trigger);
}
