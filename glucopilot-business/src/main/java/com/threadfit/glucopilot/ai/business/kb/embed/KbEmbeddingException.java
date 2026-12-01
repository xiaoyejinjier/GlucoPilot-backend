package com.threadfit.glucopilot.ai.business.kb.embed;

/**
 * 向量化失败。
 *
 * <p>刻意只带两样东西：{@link #failure()} 与一句给人看的话。厂商原始异常挂在 cause 上，
 * 但<b>不把厂商文案当契约</b>——管道只按 {@link EmbeddingFailure#retryable()} 决定重试。</p>
 */
public class KbEmbeddingException extends RuntimeException {

    private final EmbeddingFailure failure;

    public KbEmbeddingException(EmbeddingFailure failure, String message) {
        super(message);
        this.failure = failure;
    }

    public KbEmbeddingException(EmbeddingFailure failure, String message, Throwable cause) {
        super(message, cause);
        this.failure = failure;
    }

    public EmbeddingFailure failure() {
        return failure;
    }

    /** 入库错误码，例如 {@code EMBED_TIMEOUT}。 */
    public String errorCode() {
        return failure.errorCode();
    }
}
