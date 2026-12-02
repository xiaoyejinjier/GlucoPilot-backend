package com.threadfit.glucopilot.ai.business.kb.parse;

/**
 * 解析过程中的"非致命异常情况"。
 *
 * <h2>为什么警告要带机器可读的 code</h2>
 * 前端要按 code 决定怎么显示（编码回退要提示"内容可能乱码"、页眉页脚被剔除要提示"已自动忽略重复页脚"），
 * 日志与统计要按 code 聚合（哪种文档最容易触发标题启发式）。
 * 只给一段人话，这些都得靠正则再解析一遍。
 *
 * @param code    机器可读的分类
 * @param message 面向人的说明，可直接展示给运营
 */
public record ParseWarning(Code code, String message) {

    public enum Code {
        /** 文本编码不是 UTF-8，已按检测结果回退（GBK 等）。 */
        ENCODING_FALLBACK,
        /** 上报的 media type 与真实 magic 不一致。 */
        CONTENT_TYPE_MISMATCH,
        /** 标题是靠字号/长度猜出来的，不是文档显式声明的样式。 */
        HEADING_HEURISTIC,
        /** 检测到重复页眉页脚并已剔除。 */
        FOOTER_REMOVED,
        /** 整篇没识别出任何标题（切片将只能按长度切）。 */
        NO_HEADINGS,
        /** 某一块超过长度上限被硬切。 */
        HARD_CUT,
        /** 文档里存在图片但没有替代文本。 */
        IMAGE_WITHOUT_ALT,
        /** 部分页几乎没有文字但有图片，需要 OCR 才能检索。 */
        NEEDS_OCR
    }

    public static ParseWarning of(Code code, String message) {
        return new ParseWarning(code, message);
    }
}
