package com.threadfit.glucopilot.ai.business.kb.index.dto;

import com.threadfit.glucopilot.ai.business.kb.index.support.KbIndexFailure;
import com.threadfit.glucopilot.common.mq.job.JobOutcome;

/**
 * 一次索引任务的处理结果。
 *
 * <h2>为什么要把"结果"显式返回，而不是只看数据库</h2>
 * 库里只有最终态（SUCCESS/FAILED/CANCELLED），丢掉了"为什么"和"重试会不会有用"。
 * 而 {@code JobHandler} 恰恰需要后者：它要决定 ack 还是 nack 进死信。
 * 把判定收在这一个 record 里，handler 就只有一行 {@code return result.outcome()}，
 * 不会出现"某个分支忘了按失败重试"。
 *
 * <h2>状态与 JobOutcome 的映射</h2>
 * <ul>
 *   <li>{@code SUCCESS} → 正常完成</li>
 *   <li>{@code CANCELLED} → 也是 {@code SUCCESS}：文档被下架/改稿是<b>预期内</b>的放弃，
 *       重试只会重复放弃。真正的状态在 {@code kb_index_task.status} 里看得见</li>
 *   <li>{@code SKIPPED} / {@code NOT_FOUND} → 同理 ack：任务被别的实例领走了，或行已删除</li>
 *   <li>{@code FAILED} → 看 {@code retryable}：限流/超时/PG 抖动再试有用；格式不支持再试没用</li>
 * </ul>
 */
public record KbIndexResult(
        long taskId,
        Long docId,
        Integer docVersion,
        String status,
        String errorCode,
        int chunkCount,
        int readyCount,
        boolean retryable,
        long elapsedMs,
        String message) {

    /**
     * 正常完成。
     * @param taskId 索引任务 ID（`kb_index_task.id`）
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param chunkCount 切片数（落库后回写）
     * @param readyCount 已就绪的块数（`vector_state=READY` 计数）
     * @param elapsedMs 耗时（毫秒，只用于观测与落库，不参与判定）
     */
    public static KbIndexResult success(long taskId, Long docId, Integer docVersion,
                                        int chunkCount, int readyCount, long elapsedMs) {
        return new KbIndexResult(taskId, docId, docVersion, "SUCCESS", null,
                chunkCount, readyCount, false, elapsedMs,
                "已索引 " + chunkCount + " 块，向量就绪 " + readyCount + " 块");
    }

    /**
     * 运行期发现不该继续（下架、改稿、parser 版本变化）：任务是 CANCELLED，不是失败。
     * @param taskId 索引任务 ID（`kb_index_task.id`）
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param reason 操作理由（块级修订必填，≥4 字，进审计）
     * @param elapsedMs 耗时（毫秒，只用于观测与落库，不参与判定）
     */
    public static KbIndexResult cancelled(long taskId, Long docId, Integer docVersion,
                                          String reason, long elapsedMs) {
        return new KbIndexResult(taskId, docId, docVersion, "CANCELLED",
                KbIndexFailure.STATE_CHANGED.code(), 0, 0, false, elapsedMs, reason);
    }

    /**
     * 失败：{@code failure} 决定 error_code 与是否重试。
     * @param taskId 索引任务 ID（`kb_index_task.id`）
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param failure 失败原因分类（枚举值决定是否可重试）
     * @param message 消息对象（AMQP 消息或对话消息，按方法说明）
     * @param elapsedMs 耗时（毫秒，只用于观测与落库，不参与判定）
     */
    public static KbIndexResult failed(long taskId, Long docId, Integer docVersion,
                                       KbIndexFailure failure, String message, long elapsedMs) {
        return new KbIndexResult(taskId, docId, docVersion, "FAILED", failure.code(),
                0, 0, failure.retryable(), elapsedMs, message);
    }

    /**
     * 没抢到任务（别的实例已经领走，或状态已不是 PENDING）。
     * @param taskId 索引任务 ID（`kb_index_task.id`）
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param reason 操作理由（块级修订必填，≥4 字，进审计）
     */
    public static KbIndexResult skipped(long taskId, Long docId, Integer docVersion, String reason) {
        return new KbIndexResult(taskId, docId, docVersion, "SKIPPED", null, 0, 0, false, 0L, reason);
    }

    /**
     * 任务行不存在（被清理或 jobId 发错）。
     * @param taskId 索引任务 ID（`kb_index_task.id`）
     */
    public static KbIndexResult notFound(long taskId) {
        return new KbIndexResult(taskId, null, null, "NOT_FOUND", KbIndexFailure.DOC_NOT_FOUND.code(),
                0, 0, false, 0L, "任务不存在：" + taskId);
    }

    /** 交给 {@code JobHandler} 的处置结论。 */
    public JobOutcome outcome() {
        if (!"FAILED".equals(status)) {
            return JobOutcome.SUCCESS;
        }
        return retryable ? JobOutcome.RETRYABLE : JobOutcome.PERMANENT;
    }
}
