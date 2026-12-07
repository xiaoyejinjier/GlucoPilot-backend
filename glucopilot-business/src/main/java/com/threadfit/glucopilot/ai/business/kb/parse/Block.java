package com.threadfit.glucopilot.ai.business.kb.parse;

import java.util.List;

/**
 * 文档的结构化块序列——解析器的唯一产物。
 *
 * <h2>为什么输出块序列，而不是"一整段文本 + 几句话描述结构"</h2>
 * 切片要按结构切（标题边界、表格边界、代码块边界），引用要给面包屑（{@link Heading#headingPath()} 的来源），
 * 预览要让运营逐块改。这些都要求结构是<b>一等公民</b>；
 * 如果解析器只吐一段纯文本，下游就只能靠正则再猜一遍结构——那就是把已经算对的东西扔掉再算错一次。
 *
 * <h2>为什么是 sealed</h2>
 * 只有六种块，覆盖它们的分支是有限的。sealed 让 {@code switch} 在编译期就知道穷尽性，
 * 将来加一种块（比如脚注）时，所有 switch 会一起报错——这正是我们想要的提醒。
 */
public sealed interface Block {

    /** 块所在页码（从 1 开始）；无页码概念的格式（md/txt）返回 1。 */
    int pageNum();

    /**
     * 标题。
     *
     * @param level    层级，1~3（更深的一律压到 3，见 {@link ParserRegistry#MAX_HEADING_LEVEL}）
     * @param text     标题文本（已规范化、去掉编号外的空白）
     * @param pageNum  页码
     * @param numbered 是否带编号（如「3.1 用药」），用于回推层级时的加分项
     */
    record Heading(int level, String text, int pageNum, boolean numbered) implements Block {

        public Heading {
            if (level < 1) {
                level = 1;
            }
            if (text == null) {
                text = "";
            }
            text = text.trim();
        }

        /** 供切片器生成面包屑：只含自身文本（父级由切片器用标题栈拼）。 */
        public String headingPath() {
            return text;
        }
    }

    /**
     * 正文段落。
     *
     * @param text     段落文本，段落内部的软换行已被规范化成一个空格
     * @param pageNum  页码
     * @param indent   缩进标记（如 {@code "  "}、{@code "- "}），用于让切片后的文本仍看得出层级；无缩进为 {@code ""}
     */
    record Paragraph(String text, int pageNum, String indent) implements Block {

        public Paragraph {
            if (text == null) {
                text = "";
            }
            if (indent == null) {
                indent = "";
            }
        }

        /**
         * 正文块的便捷构造（无缩进标记）。{@code indent} 为 null 表示普通段落。
         * @param text 待处理文本（已规范化或待规范化，按方法说明）
         * @param pageNum 页码，从 1 起
         */
        public Paragraph(String text, int pageNum) {
            this(text, pageNum, "");
        }
    }

    /**
     * 表格。整表保留为一个块——切片器会在超限时按「表头 + 每 N 行」切，
     * 而不是在解析阶段就拍平成一行行文本（拍平之后表头与单元格的对应关系就没了）。
     *
     * @param header   表头（可为空列表：无表头的表）
     * @param rows     数据行，每行单元格数与 header 等长（缺失补空串、多余截断）
     * @param pageNum  页码
     * @param caption  表格标题（如「表 3-1 常用降糖药」），无则 {@code ""}
     */
    record Table(List<String> header, List<List<String>> rows, int pageNum, String caption) implements Block {

        public Table {
            header = header == null ? List.of() : List.copyOf(header);
            rows = rows == null ? List.of() : List.copyOf(rows);
            if (caption == null) {
                caption = "";
            }
        }

        /** Markdown 风格的渲染，供 {@link ParsedDocument#plainText()} 与切片共用。 */
        public String render() {
            StringBuilder sb = new StringBuilder();
            if (!caption.isEmpty()) {
                sb.append(caption).append('\n');
            }
            if (!header.isEmpty()) {
                sb.append(String.join(" | ", header)).append('\n');
            }
            for (List<String> row : rows) {
                sb.append(String.join(" | ", row)).append('\n');
            }
            return sb.toString().stripTrailing();
        }
    }

    /**
     * 代码块（Markdown 围栏、DOCX 等宽字体段落）。
     *
     * @param lang     语言标记，未知为 {@code ""}
     * @param text     代码原文（保留换行与缩进，不折叠空白）
     * @param pageNum  页码
     */
    record Code(String lang, String text, int pageNum) implements Block {

        public Code {
            if (lang == null) {
                lang = "";
            }
            if (text == null) {
                text = "";
            }
        }
    }

    /**
     * 图片引用。只留替代文本，不留二进制——图片内容不参与检索，
     * 留着字节只会让解析结果膨胀到几百 MB。
     *
     * @param alt     替代文本（Markdown 的 alt、DOCX 的图片描述），可能为空
     * @param pageNum 页码
     */
    record ImageRef(String alt, int pageNum) implements Block {

        public ImageRef {
            if (alt == null) {
                alt = "";
            }
        }
    }

    /**
     * 分页标记。切片器用它判断"这一块跨了几页"（{@code page_from/page_to}），
     * 也用它避免把上一页末尾与下一页开头粘成一句。
     *
     * @param pageNum 即将开始的页码
     */
    record PageBreak(int pageNum) implements Block {
    }

    /** Markdown / 文档流的字符长度（代码块按原样，表格按渲染后）。 */
    static int charCount(Block block) {
        if (block instanceof Heading h) {
            return h.text().length();
        }
        if (block instanceof Paragraph p) {
            return p.text().length();
        }
        if (block instanceof Table t) {
            return t.render().length();
        }
        if (block instanceof Code c) {
            return c.text().length();
        }
        if (block instanceof ImageRef i) {
            return i.alt().length();
        }
        return 0;
    }

    /** 该块的纯文本（分页标记为空串）。 */
    static String textOf(Block block) {
        if (block instanceof Heading h) {
            return h.text();
        }
        if (block instanceof Paragraph p) {
            return p.text();
        }
        if (block instanceof Table t) {
            return t.render();
        }
        if (block instanceof Code c) {
            return c.text();
        }
        if (block instanceof ImageRef i) {
            return i.alt();
        }
        return "";
    }

    /** 供日志/调试用的一行描述，不含正文全文。 */
    static String describe(Block block) {
        return switch (block) {
            case Heading h -> "heading@L" + h.level() + "#p" + h.pageNum();
            case Paragraph p -> "para#p" + p.pageNum();
            case Table t -> "table" + t.rows().size() + "x" + t.header().size() + "#p" + t.pageNum();
            case Code c -> "code(" + c.lang() + ")#p" + c.pageNum();
            case ImageRef i -> "image#p" + i.pageNum();
            case PageBreak b -> "pagebreak#" + b.pageNum();
        };
    }

    /** 便于日志与测试断言的紧凑视图：每块一行「kind@page」。 */
    static List<String> summarize(List<Block> blocks) {
        return blocks.stream().map(Block::describe).toList();
    }
}
