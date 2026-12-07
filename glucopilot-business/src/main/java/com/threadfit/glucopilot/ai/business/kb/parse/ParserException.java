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

    /**
     * 构造一个解析失败。
     * @param code 失败分类（决定是否可重试、是否转 OCR）
     * @param message 人可读描述
     * @param code 错误码或业务编码（按方法说明）
     * @param message 消息对象（AMQP 消息或对话消息，按方法说明）
     */
    public ParserException(ParseFailureCode code, String message) {
        super(message);
        this.code = code;
    }

    /**
     * 构造一个解析失败并保留原始异常。
     * @param code 失败分类
     * @param message 人可读描述
     * @param cause 原始异常
     * @param code 错误码或业务编码（按方法说明）
     * @param message 消息对象（AMQP 消息或对话消息，按方法说明）
     * @param cause 原始异常（只用于归类与日志，不向上抛）
     */
    public ParserException(ParseFailureCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    /**
     * 失败分类，供索引管道映射成 {@code PARSE_*} 错误码。
     */
    public ParseFailureCode code() {
        return code;
    }
}
