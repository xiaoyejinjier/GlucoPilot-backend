package com.threadfit.glucopilot.ai.business.kb.embed;

/**
 * 向量化失败的分类。
 *
 * <p>为什么需要分类而不是直接抛厂商异常：知识库索引任务要把失败写进
 * {@code kb_index_task.error_code}，并且<b>按类别决定重试与否</b>——
 * 超时/限流可以重试，密钥错/模型名错重试一万次也没用。把判断压在这一层，
 * 管道侧就只认一个枚举，不必去解析厂商的报错文案（文案会变，枚举不会）。</p>
 *
 * <p>命名与管道文档 {@code EMBED_*} 约定一致：{@link #errorCode()} 直接就是入库值。</p>
 */
public enum EmbeddingFailure {

    /** 密钥无效 / 无权限。重试无意义。 */
    AUTH("EMBED_AUTH"),

    /** 模型名不存在或当前账号未开通。重试无意义。 */
    MODEL_NOT_FOUND("EMBED_MODEL_NOT_FOUND"),

    /** 被限流或额度不足。可重试（应退避）。 */
    RATE_LIMIT("EMBED_RATE_LIMIT"),

    /** 超时。可重试。 */
    TIMEOUT("EMBED_TIMEOUT"),

    /** 网络不可达 / 连接被拒。可重试。 */
    NETWORK("EMBED_NETWORK"),

    /** 返回的向量维度与配置不一致。重试无意义（配置错了）。 */
    DIMENSION("EMBED_DIMENSION"),

    /** 返回空的向量列表 / 条数对不上。可重试一次。 */
    EMPTY_RESULT("EMBED_EMPTY"),

    /** 其它未知错误。按可重试处理，但要在日志里留原始消息。 */
    UNKNOWN("EMBED_UNKNOWN");

    private final String errorCode;

    EmbeddingFailure(String errorCode) {
        this.errorCode = errorCode;
    }

    /** 入库用的错误码，直接写进 {@code kb_index_task.error_code}。 */
    public String errorCode() {
        return errorCode;
    }

    /** 这个失败值得再试一次吗？ */
    public boolean retryable() {
        return this == RATE_LIMIT || this == TIMEOUT || this == NETWORK || this == UNKNOWN || this == EMPTY_RESULT;
    }
}
