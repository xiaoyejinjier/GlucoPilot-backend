package com.threadfit.glucopilot.ai.business.kb.index.support;

/**
 * 管道内部异常：携带 {@link KbIndexFailure}，由管道统一翻译成任务状态。
 *
 * <p>为什么不直接抛 {@code BizException}：索引跑在 MQ 消费者里，没有 HTTP 请求可回。
 * 需要携带的信息只有"哪一类失败、能否重试、给人看的一句话"。</p>
 */
public class KbIndexException extends RuntimeException {

    private final KbIndexFailure failure;

    /**
     * 包装一个索引失败。
     * @param failure 失败分类（决定任务行的 {@code error_code} 与是否可重试）
     * @param message 人可读描述，写入 {@code error_msg}
     * @param failure 失败原因分类（枚举值决定是否可重试）
     * @param message 消息对象（AMQP 消息或对话消息，按方法说明）
     */
    public KbIndexException(KbIndexFailure failure, String message) {
        super(message);
        this.failure = failure;
    }

    /**
     * 包装一个索引失败并保留原始异常。
     * @param failure 失败分类
     * @param message 人可读描述
     * @param cause 原始异常
     * @param failure 失败原因分类（枚举值决定是否可重试）
     * @param message 消息对象（AMQP 消息或对话消息，按方法说明）
     * @param cause 原始异常（只用于归类与日志，不向上抛）
     */
    public KbIndexException(KbIndexFailure failure, String message, Throwable cause) {
        super(message, cause);
        this.failure = failure;
    }

    /**
     * 本次失败的分类，供管道映射成 {@code error_code} 与 {@code JobOutcome}。
     */
    public KbIndexFailure failure() {
        return failure;
    }
}
