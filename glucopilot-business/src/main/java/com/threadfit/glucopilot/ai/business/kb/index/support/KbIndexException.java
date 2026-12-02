package com.threadfit.glucopilot.ai.business.kb.index.support;

/**
 * 管道内部异常：携带 {@link KbIndexFailure}，由管道统一翻译成任务状态。
 *
 * <p>为什么不直接抛 {@code BizException}：索引跑在 MQ 消费者里，没有 HTTP 请求可回。
 * 需要携带的信息只有"哪一类失败、能否重试、给人看的一句话"。</p>
 */
public class KbIndexException extends RuntimeException {

    private final KbIndexFailure failure;

    public KbIndexException(KbIndexFailure failure, String message) {
        super(message);
        this.failure = failure;
    }

    public KbIndexException(KbIndexFailure failure, String message, Throwable cause) {
        super(message, cause);
        this.failure = failure;
    }

    public KbIndexFailure failure() {
        return failure;
    }
}
