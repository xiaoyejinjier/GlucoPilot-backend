package com.threadfit.glucopilot.ai.business.kb.parse;

/**
 * 解析失败的分类。写进 {@code kb_index_task.error_code}，可聚合、可判定是否重试。
 *
 * <h2>{@link #NEEDS_OCR} 为什么不叫错误</h2>
 * 扫描版 PDF 解析不出文字是<b>符合预期</b>的结果：它需要另一条链路（OCR），
 * 不是"解析器坏了"。把它算成失败会让报表里出现一堆假故障，也会让重试逻辑白跑三次。
 * 所以它照样抛 {@link ParserException}（这次解析确实没拿到内容），但 {@link #retryable()} 是 false，
 * 且上层要转成 {@code NEEDS_OCR} 提示而不是红色错误。
 */
public enum ParseFailureCode {

    /** 格式不支持（{@code .doc}、HTML、未知扩展名）。 */
    UNSUPPORTED_FORMAT(false),
    /** 文件超过大小上限。 */
    TOO_LARGE(false),
    /** 文件损坏、加密、或结构不合法（PDF 的 EOF 缺失、docx 不是 zip 等）。 */
    CORRUPTED(false),
    /** 解析成功但没有任何内容（空文档、全是空白）。 */
    EMPTY_DOCUMENT(false),
    /** 需要 OCR（扫描件、纯图片页）。 */
    NEEDS_OCR(false),
    /** 文本编码无法识别。 */
    ENCODING_UNDETECTABLE(false),
    /** 解析超时；换台更闲的机器可能成功，所以可重试。 */
    TIMEOUT(true),
    /** 解析器自身异常；可重试一次，仍失败则需要人看。 */
    INTERNAL(true);

    private final boolean retryable;

    ParseFailureCode(boolean retryable) {
        this.retryable = retryable;
    }

    /** 是否值得重试（对应 {@code JobOutcome.RETRYABLE}）。 */
    public boolean retryable() {
        return retryable;
    }
}
