package com.threadfit.glucopilot.ai.business.kb.parse.support;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserRegistry;
import com.threadfit.glucopilot.ai.business.kb.parse.TextNormalizer;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown 扫描器：手写状态机，**不用一串正则去"硬删"**。
 *
 * <h2>为什么不能靠"先把代码块删掉、再全文套正则"</h2>
 * 这个思路在真实文档上会连锁出错：删代码块会让行号错位（后面所有位置都对不上），
 * 而代码块里的 {@code #} 注释、{@code |} 字符、{@code - } 开头会被后面的正则当成标题、表格、列表。
 * 状态机的做法是"一行一行读，读到 ``` 就进入代码状态、直到下一个 ```"，天然免疫这类串扰。
 *
 * <p>支持：ATX 标题、setext 标题（=== / ---）、围栏代码块、GFM 表格、块级图片、列表、
 * 引用块、水平线。不做：内联 HTML、脚注、HTML 表格——遇到就当普通正文，宁可少认一种结构。</p>
 */
public final class MarkdownScanner {

    private static final Pattern ATX = Pattern.compile("^(#{1,6})\\s*(.+?)\\s*#*\\s*$");
    private static final Pattern FENCE = Pattern.compile("^(```+|~~~+)\\s*(\\S*)\\s*$");
    private static final Pattern SETEXT = Pattern.compile("^(=+|-+)\\s*$");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile("^\\s*\\|?[\\s:-]+\\|[\\s:|-]*$");
    private static final Pattern IMAGE = Pattern.compile("^!\\[([^\\]]*)]\\(([^)]*)\\)\\s*$");
    private static final Pattern LIST_ITEM = Pattern.compile("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$");
    private static final Pattern QUOTE = Pattern.compile("^\\s*>\\s?(.*)$");
    private static final Pattern HORIZONTAL_RULE = Pattern.compile("^\\s*([-*_])\\1{2,}\\s*$");

    private MarkdownScanner() {
    }

    /** 扫描结果。 */
    public record ScanResult(String title, List<Block> blocks, List<ParseWarning> warnings) {
    }

    /**
     * 扫描整篇 Markdown。
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static ScanResult scan(String text) {
        List<Block> blocks = new ArrayList<>();
        List<ParseWarning> warnings = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        String title = "";
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];

            Matcher fence = FENCE.matcher(line.trim());
            if (fence.matches()) {
                String marker = fence.group(1);
                String lang = fence.group(2);
                StringBuilder code = new StringBuilder();
                i++;
                boolean closed = false;
                while (i < lines.length) {
                    String inner = lines[i];
                    if (inner.trim().startsWith(marker.substring(0, 3))) {
                        closed = true;
                        i++;
                        break;
                    }
                    code.append(inner).append('\n');
                    i++;
                }
                if (!closed) {
                    warnings.add(ParseWarning.of(ParseWarning.Code.HARD_CUT, "代码块没有结束标记，已按到文末处理"));
                }
                String body = code.toString().stripTrailing();
                if (!body.isEmpty()) {
                    blocks.add(new Block.Code(lang, body, 1));
                }
                continue;
            }

            Matcher atx = ATX.matcher(line);
            if (atx.matches()) {
                int level = ParserRegistry.clampLevel(atx.group(1).length());
                String heading = TextNormalizer.normalizeLine(atx.group(2));
                if (!heading.isEmpty()) {
                    blocks.add(new Block.Heading(level, heading, 1, HeadingHeuristics.looksNumbered(heading)));
                    if (title.isEmpty() && level == 1) {
                        title = heading;
                    }
                }
                i++;
                continue;
            }

            // setext 标题：当前行非空 + 下一行全是 = 或 -
            if (!line.isBlank() && i + 1 < lines.length && SETEXT.matcher(lines[i + 1].trim()).matches()
                    && !line.trim().startsWith("|")) {
                boolean level1 = lines[i + 1].trim().startsWith("=");
                String heading = TextNormalizer.normalizeLine(line);
                blocks.add(new Block.Heading(level1 ? 1 : 2, heading, 1, HeadingHeuristics.looksNumbered(heading)));
                if (title.isEmpty() && level1) {
                    title = heading;
                }
                i += 2;
                continue;
            }

            // GFM 表格：当前行含 | 且下一行是分隔行
            if (line.contains("|") && i + 1 < lines.length
                    && TABLE_SEPARATOR.matcher(lines[i + 1]).matches()) {
                List<String> header = splitRow(line);
                List<List<String>> rows = new ArrayList<>();
                i += 2;
                while (i < lines.length && lines[i].contains("|") && !lines[i].isBlank()) {
                    List<String> row = splitRow(lines[i]);
                    // 行长不齐时补齐/截断，保证与表头等宽（下游按列取值的约定）
                    rows.add(fit(row, header.size()));
                    i++;
                }
                if (!header.isEmpty()) {
                    blocks.add(new Block.Table(header, rows, 1, ""));
                }
                continue;
            }

            Matcher image = IMAGE.matcher(line.trim());
            if (image.matches()) {
                String alt = TextNormalizer.normalizeLine(image.group(1));
                blocks.add(new Block.ImageRef(alt, 1));
                if (alt.isEmpty()) {
                    warnings.add(ParseWarning.of(ParseWarning.Code.IMAGE_WITHOUT_ALT, "图片缺少替代文本，检索时不可见"));
                }
                i++;
                continue;
            }

            Matcher list = LIST_ITEM.matcher(line);
            if (list.matches()) {
                String indent = list.group(1);
                String marker = list.group(2);
                String body = TextNormalizer.normalizeLine(list.group(3));
                blocks.add(new Block.Paragraph(marker + " " + body, 1, indent));
                i++;
                continue;
            }

            Matcher quote = QUOTE.matcher(line);
            if (quote.matches()) {
                StringBuilder body = new StringBuilder();
                while (i < lines.length) {
                    Matcher q = QUOTE.matcher(lines[i]);
                    if (!q.matches()) {
                        break;
                    }
                    if (body.length() > 0) {
                        body.append(' ');
                    }
                    body.append(TextNormalizer.normalizeLine(q.group(1)));
                    i++;
                }
                if (body.length() > 0) {
                    blocks.add(new Block.Paragraph(body.toString(), 1, ""));
                }
                continue;
            }

            if (HORIZONTAL_RULE.matcher(line).matches() || line.isBlank()) {
                i++;
                continue;
            }

            // 普通段落：连续非空、且不是上述结构行，合并成一段
            int paragraphStart = i;
            StringBuilder paragraph = new StringBuilder();
            while (i < lines.length && !lines[i].isBlank()
                    && !FENCE.matcher(lines[i].trim()).matches()
                    && !ATX.matcher(lines[i]).matches()
                    && !LIST_ITEM.matcher(lines[i]).matches()
                    && !QUOTE.matcher(lines[i]).matches()
                    && !IMAGE.matcher(lines[i].trim()).matches()
                    && !HORIZONTAL_RULE.matcher(lines[i]).matches()
                    && !(lines[i].contains("|") && i + 1 < lines.length
                    && TABLE_SEPARATOR.matcher(lines[i + 1]).matches())) {
                if (paragraph.length() > 0) {
                    paragraph.append(' ');
                }
                paragraph.append(TextNormalizer.normalizeLine(lines[i]));
                i++;
            }
            if (paragraph.length() > 0) {
                blocks.add(new Block.Paragraph(paragraph.toString(), 1, ""));
            }
            // 安全阀：将来加新规则时若出现"一个分支都没命中、也没前进"的情况，必须往前走，
            // 否则解析会死循环——这种 bug 在线上表现为"上传卡住"，比解析结果差严重得多
            if (i == paragraphStart) {
                i++;
            }
        }
        return new ScanResult(title, blocks, warnings);
    }

    /** 按 {@code |} 拆单元格，去掉首尾空单元格。 */
    static List<String> splitRow(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("|")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.endsWith("|")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        List<String> cells = new ArrayList<>();
        for (String cell : trimmed.split("\\|", -1)) {
            cells.add(TextNormalizer.normalizeLine(cell));
        }
        return cells;
    }

    /** 让单元格数与表头一致：少了补空串，多了截断。 */
    static List<String> fit(List<String> row, int width) {
        List<String> out = new ArrayList<>(width);
        for (int i = 0; i < width; i++) {
            out.add(i < row.size() ? row.get(i) : "");
        }
        return out;
    }
}
