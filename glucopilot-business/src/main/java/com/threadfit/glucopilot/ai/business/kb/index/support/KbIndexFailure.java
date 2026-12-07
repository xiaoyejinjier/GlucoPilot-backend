package com.threadfit.glucopilot.ai.business.kb.index.support;

import com.threadfit.glucopilot.ai.business.kb.parse.ParseFailureCode;

/**
 * 索引管道的失败分类：写进 {@code kb_index_task.error_code}，并决定 {@code JobOutcome}。
 *
 * <h2>为什么不用一个 {@code String errorCode} 到处传</h2>
 * 这张表的价值是**可聚合**（"这一周失败最多的是哪一种"），前提是取值有限且稳定。
 * 用字符串字面量散在代码里，半年后就会出现 {@code PG_DOWN} / {@code pg_down} / {@code PGUnavailable}
 * 三种写法，报表直接失去意义。枚举同时把"可否重试"绑在取值上，避免调用点各写一遍判断。
 *
 * <h2>与 {@link ParseFailureCode} 的关系</h2>
 * 解析层有自己的枚举（那是解析器契约的一部分，不能改），这里做一次映射：
 * {@code PARSE_} 前缀 + 保留可重试性。{@code NEEDS_OCR} 不算失败——它映射成
 * {@link #PARSE_NEEDS_OCR}（不可重试），由上层转成"请走 OCR"的提示。
 *
 * <h2>embedding 的失败为什么不在这里</h2>
 * 那一类是供应商语义，已经由 {@code EmbeddingFailure} 定义（含 {@code errorCode()}/{@code retryable()}）。
 * 再抄一份只会让两边慢慢漂开；管道直接用它的取值。
 */
public enum KbIndexFailure {

    /** 格式不支持（.doc / HTML / 未知扩展名）。 */
    PARSE_UNSUPPORTED("PARSE_UNSUPPORTED", false),
    /** 超过 30MB。 */
    PARSE_TOO_LARGE("PARSE_TOO_LARGE", false),
    /** 损坏、加密、结构不合法。 */
    PARSE_CORRUPT("PARSE_CORRUPT", false),
    /** 解析成功但没有任何内容。 */
    PARSE_EMPTY("PARSE_EMPTY", false),
    /** 扫描件/纯图片页：不是故障，需要走 OCR。 */
    PARSE_NEEDS_OCR("PARSE_NEEDS_OCR", false),
    /** 编码无法识别。 */
    PARSE_ENCODING("PARSE_ENCODING", false),
    /** 解析超时：换台更闲的机器可能成功。 */
    PARSE_TIMEOUT("PARSE_TIMEOUT", true),
    /** 解析器内部异常。 */
    PARSE_INTERNAL("PARSE_INTERNAL", true),

    /** 切块后 0 块（正文全是噪声）：需要人工补正文。 */
    CHUNK_EMPTY("CHUNK_EMPTY", false),
    /** 单块切不动（超长不可断串）：切片 bug 或极端内容，要人看。 */
    CHUNK_TOO_LONG("CHUNK_TOO_LONG", false),

    /** 文档或版本行不存在（被删/被回滚）。 */
    DOC_NOT_FOUND("DOC_NOT_FOUND", false),
    /** 原文对象不在存储里（或 MANUAL/URL 类型没有原文）。 */
    STORAGE_MISSING("STORAGE_MISSING", false),

    /** 版本/状态在运行期变化（下架、改稿、parser 版本变）：任务置 CANCELLED。 */
    STATE_CHANGED("STATE_CHANGED", false),

    /** PG 不可用。 */
    PG_DOWN("PG_DOWN", true),
    /** PG 写入失败（非连接问题，例如 CHECK 约束拒绝）。 */
    PG_WRITE_FAILED("PG_WRITE_FAILED", true),

    /** 未分类异常：可重试 + ERROR 栈，便于发现新问题。 */
    INTERNAL("INTERNAL", true);

    private final String code;

    private final boolean retryable;

    KbIndexFailure(String code, boolean retryable) {
        this.code = code;
        this.retryable = retryable;
    }

    /** 入库值（{@code kb_index_task.error_code}）。 */
    public String code() {
        return code;
    }

    /** 是否值得让 {@code JobRetryReplayer} 再试。 */
    public boolean retryable() {
        return retryable;
    }

    /**
     * 解析层枚举 → 管道枚举（一一对应，前缀统一为 {@code PARSE_}）。
     * @param code 错误码或业务编码（按方法说明）
     */
    public static KbIndexFailure fromParse(ParseFailureCode code) {
        return switch (code) {
            case UNSUPPORTED_FORMAT -> PARSE_UNSUPPORTED;
            case TOO_LARGE -> PARSE_TOO_LARGE;
            case CORRUPTED -> PARSE_CORRUPT;
            case EMPTY_DOCUMENT -> PARSE_EMPTY;
            case NEEDS_OCR -> PARSE_NEEDS_OCR;
            case ENCODING_UNDETECTABLE -> PARSE_ENCODING;
            case TIMEOUT -> PARSE_TIMEOUT;
            case INTERNAL -> PARSE_INTERNAL;
        };
    }
}
