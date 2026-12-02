package com.threadfit.glucopilot.ai.business.kb.parse;

/**
 * 解析失败。
 *
 * <p>为什么不是 {@code BizException}：解析在索引管道里跑（MQ 消费、后台任务），
 * 不属于任何一次 HTTP 请求；它需要携带的是"分类 + 是否可重试"，
 * 而不是 HTTP 状态码。由调用方（管道/接口层）翻译成用户可读的错误。</p>
 */
public class ParserException extends RuntimeException {

    private final ParseFailureCode code;

    public ParserException(ParseFailureCode code, String message) {
        super(message);
        this.code = code;
    }

    public ParserException(ParseFailureCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public ParseFailureCode code() {
        return code;
    }
}
