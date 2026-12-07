package com.threadfit.glucopilot.ai.business.kb.parse;

/**
 * 解析统计。它不是日志的附属品：运营在预览页看到的就是这些数字
 * （「识别出 37 块、12 个标题、第 3 页是空的、需要 OCR」），排查时也靠它判断是解析器问题还是文档问题。
 *
 * @param pages            页数（md/txt 恒为 1）
 * @param headings         标题块数
 * @param blocks           块总数（含分页标记）
 * @param chars            正文字符数（按码点，不含标签与分页标记）
 * @param skippedEmptyPages 没有取到任何文本的页数
 * @param needsOcr         是否需要 OCR（整页几乎没有字符、但页面上有图片）
 * @param ocrPages         判定为需要 OCR 的页数
 * @param charset          文本类文档实际使用的字符集（pdf/docx 为 {@code null}）
 * @param normalizerVersion 规范化规则版本，见 {@link TextNormalizer#VERSION}
 * @param elapsedMs        解析耗时
 */
public record ParseStats(
        int pages,
        int headings,
        int blocks,
        int chars,
        int skippedEmptyPages,
        boolean needsOcr,
        int ocrPages,
        String charset,
        String normalizerVersion,
        long elapsedMs) {

    /**
     * 最简构造：用于 md/txt 这类"一页、无 OCR"的格式。
     * @param blocks 块序列（解析结果，按文档顺序，不修改入参）
     * @param headings 标题数（统计用）
     * @param chars 正文字符数（按码点计）
     * @param charset 字符集（解码时探测所得，用于回显与告警）
     */
    public static ParseStats simple(int blocks, int headings, int chars, String charset) {
        return new ParseStats(1, headings, blocks, chars, 0, false, 0, charset,
                TextNormalizer.VERSION, 0L);
    }

    /**
     * 补上耗时（解析完成后再填，所以需要一次不可变拷贝）。
     * @param elapsedMs 解析耗时（毫秒）
     * @return 带耗时的新统计对象
     * @param elapsedMs 耗时（毫秒，只用于观测与落库，不参与判定）
     */
    public ParseStats withElapsed(long elapsedMs) {
        return new ParseStats(pages, headings, blocks, chars, skippedEmptyPages, needsOcr, ocrPages,
                charset, normalizerVersion, elapsedMs);
    }
}
