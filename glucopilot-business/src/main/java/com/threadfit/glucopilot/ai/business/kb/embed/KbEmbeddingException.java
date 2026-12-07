package com.threadfit.glucopilot.ai.business.kb.embed;

/**
 * 向量化失败。
 *
 * <p>刻意只带两样东西：{@link #failure()} 与一句给人看的话。厂商原始异常挂在 cause 上，
 * 但<b>不把厂商文案当契约</b>——管道只按 {@link EmbeddingFailure#retryable()} 决定重试。</p>
 */
public class KbEmbeddingException extends RuntimeException {

    private final EmbeddingFailure failure;

    /**
     * 包装一次向量化失败。
     * @param failure 失败分类（决定 {@code error_code} 与是否可重试）
     * @param message 人可读的描述，会写进索引任务的 {@code error_msg}
     * @param failure 失败原因分类（枚举值决定是否可重试）
     * @param message 消息对象（AMQP 消息或对话消息，按方法说明）
     */
    public KbEmbeddingException(EmbeddingFailure failure, String message) {
        super(message);
        this.failure = failure;
    }

    /**
     * 包装一次向量化失败并保留原始异常（分类时用来判断 cause 链）。
     * @param failure 失败分类
     * @param message 人可读的描述
     * @param cause 厂商返回的原始异常
     * @param failure 失败原因分类（枚举值决定是否可重试）
     * @param message 消息对象（AMQP 消息或对话消息，按方法说明）
     * @param cause 原始异常（只用于归类与日志，不向上抛）
     */
    public KbEmbeddingException(EmbeddingFailure failure, String message, Throwable cause) {
        super(message, cause);
        this.failure = failure;
    }

    /**
     * 本次失败的分类，供上层映射成 {@code EMBED_*} 错误码并决定是否重试。
     */
    public EmbeddingFailure failure() {
        return failure;
    }

    /** 入库错误码，例如 {@code EMBED_TIMEOUT}。 */
    public String errorCode() {
        return failure.errorCode();
    }
}
