package com.threadfit.glucopilot.ai.business.kb.parse.docx;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.ai.business.kb.parse.DocumentFormat;
import com.threadfit.glucopilot.ai.business.kb.parse.DocumentParser;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseFailureCode;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseStats;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParsedDocument;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserException;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserRegistry;
import com.threadfit.glucopilot.ai.business.kb.parse.TextNormalizer;
import com.threadfit.glucopilot.ai.business.kb.parse.support.HeadingHeuristics;
import com.threadfit.glucopilot.ai.business.kb.parse.support.TableBuilder;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFPicture;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DOCX 解析器。
 *
 * <h2>为什么用 {@code getBodyElements()} 而不是分别遍历段落和表格</h2>
 * {@code doc.getParagraphs()} 与 {@code doc.getTables()} 是两个独立列表，
 * 合并它们必然拿不到原始顺序——而"表格在哪个标题下面"正是切片的依据。
 * {@code getBodyElements()} 按文档流返回，是唯一的保序视图。
 *
 * <h2>标题判定顺序</h2>
 * ①样式名（heading 1 / 标题 1 / title）→ ②{@code outlineLvl} → ③启发式（全加粗 + 行短 + 不像句子）。
 * 前两者是文档显式声明的，可信；第三条会记 {@code HEADING_HEURISTIC} 警告，让运营知道"这是猜的"。
 *
 * <h2>页码</h2>
 * docx 没有"页"的概念（分页由渲染器决定），所以所有块 {@code pageNum=1}。
 * 这不是缺陷而是事实：非要按页切，反而会把同一节切碎（切片设计 R1 正是批评这一点）。
 */
@Component
    /**
     * <p>DOCX 解析：用 {@code getBodyElements()} 保持段落与表格的文档顺序。</p>
     * <p>标题判定三级兜底：样式名（Heading1/标题 1）→ {@code pPr.outlineLvl} → "加粗且短"的启发式；
     * 走启发式时记 {@link ParseWarning.Code#HEADING_HEURISTIC}，让运营知道这一段是猜的。
     * DOCX 无页概念，所有块 {@code pageNum = 1}。</p>
     */
public class DocxDocumentParser implements DocumentParser {

    private static final Pattern HEADING_STYLE = Pattern.compile("^\\s*(?:heading|标题|h)\\s*([1-6])\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HEADING_STYLE_NUMERIC = Pattern.compile("^\\s*([1-6])\\s*$");

    @Override
    /** {@inheritDoc} */
    public DocumentFormat format() {
        return DocumentFormat.DOCX;
    }

    @Override
    /** {@inheritDoc} */
    /**
     * 本格式的实现要点：{@code getBodyElements()} 保序 → 标题三级兜底（样式名 →
     * {@code pPr.outlineLvl} → 加粗短行）→ 表格按 {@code gridSpan} 展开 →
     * 图片取 {@code wp:docPr descr} 作 alt（缺失记 {@link ParseWarning.Code#IMAGE_WITHOUT_ALT}）。
     * <p>DOCX 无页概念，所有块 {@code pageNum = 1}。</p>
     * @param source 数据来源（`kb_doc_version.source_type`：UPLOAD / MANUAL / URL）
     */
    public ParsedDocument parse(ParseSource source) {
        long started = System.currentTimeMillis();
        List<Block> blocks = new ArrayList<>();
        List<ParseWarning> warnings = new ArrayList<>();
        String title;
        int headings = 0;
        int chars = 0;
        int imageWithoutAlt = 0;

        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(source.bytes()))) {
            for (IBodyElement element : doc.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    ParsedParagraph parsed = readParagraph(paragraph, doc, warnings);
                    if (parsed.block() != null) {
                        blocks.add(parsed.block());
                        if (parsed.block() instanceof Block.Heading) {
                            headings++;
                        }
                        chars += Block.charCount(parsed.block());
                    }
                    imageWithoutAlt += parsed.imageWithoutAlt();
                } else if (element instanceof XWPFTable table) {
                    Block.Table parsedTable = readTable(table);
                    if (parsedTable != null) {
                        blocks.add(parsedTable);
                        chars += Block.charCount(parsedTable);
                    }
                }
            }
            title = doc.getProperties() == null || doc.getProperties().getCoreProperties() == null
                    ? "" : orEmpty(doc.getProperties().getCoreProperties().getTitle());
        } catch (ParserException e) {
            throw e;
        } catch (Exception e) {
            throw new ParserException(ParseFailureCode.CORRUPTED,
                    "无法读取 docx 文件（可能已损坏、被加密或不是 docx）", e);
        }

        if (blocks.isEmpty()) {
            throw new ParserException(ParseFailureCode.EMPTY_DOCUMENT, "文档没有可提取的内容");
        }
        if (headings == 0) {
            warnings.add(ParseWarning.of(ParseWarning.Code.NO_HEADINGS,
                    "没有识别出标题样式，切片将按长度进行——建议在 Word 里使用「标题 1/2/3」样式"));
        }
        if (imageWithoutAlt > 0) {
            warnings.add(ParseWarning.of(ParseWarning.Code.IMAGE_WITHOUT_ALT,
                    imageWithoutAlt + " 张图片没有替代文本，检索时不可见"));
        }
        if (title.isEmpty()) {
            title = firstHeadingText(blocks, source);
        }

        ParseStats stats = new ParseStats(1, headings, blocks.size(), chars, 0, false, 0, null,
                TextNormalizer.VERSION, System.currentTimeMillis() - started);
        return new ParsedDocument(title, DocumentFormat.DOCX, blocks, stats, warnings);
    }

    private ParsedParagraph readParagraph(XWPFParagraph paragraph, XWPFDocument doc,
                                          List<ParseWarning> warnings) {
        String text = TextNormalizer.normalizeLine(paragraph.getText());
        int imageWithoutAlt = 0;
        for (XWPFRun run : paragraph.getRuns()) {
            List<XWPFPicture> pictures = run.getEmbeddedPictures();
            if (pictures != null && !pictures.isEmpty()) {
                String alt = pictures.get(0).getDescription();
                if (alt == null || alt.isBlank()) {
                    imageWithoutAlt++;
                }
            }
        }

        if (text.isEmpty()) {
            // 只有图片的段落仍要保留图片引用，否则"图 3 用药流程"这类关键图完全不可见
            if (imageWithoutAlt > 0) {
                return new ParsedParagraph(new Block.ImageRef("", 1), imageWithoutAlt);
            }
            return new ParsedParagraph(null, 0);
        }

        int styleLevel = levelFromStyle(paragraph, doc);
        if (styleLevel > 0) {
            return new ParsedParagraph(new Block.Heading(ParserRegistry.clampLevel(styleLevel), text, 1,
                    HeadingHeuristics.looksNumbered(text)), imageWithoutAlt);
        }

        int outlineLevel = levelFromOutline(paragraph);
        if (outlineLevel > 0) {
            return new ParsedParagraph(new Block.Heading(ParserRegistry.clampLevel(outlineLevel), text, 1,
                    HeadingHeuristics.looksNumbered(text)), imageWithoutAlt);
        }

        if (isCodeStyle(paragraph, doc)) {
            return new ParsedParagraph(new Block.Code("", paragraph.getText(), 1), imageWithoutAlt);
        }

        if (looksLikeBoldHeading(paragraph, text)) {
            warnings.add(ParseWarning.of(ParseWarning.Code.HEADING_HEURISTIC,
                    "「" + abbreviate(text) + "」没有使用标题样式，已按加粗短行猜为三级标题"));
            return new ParsedParagraph(new Block.Heading(ParserRegistry.MAX_HEADING_LEVEL, text, 1,
                    HeadingHeuristics.looksNumbered(text)), imageWithoutAlt);
        }

        return new ParsedParagraph(new Block.Paragraph(text, 1, indentOf(paragraph)), imageWithoutAlt);
    }

    private Block.Table readTable(XWPFTable table) {
        List<List<TableBuilder.Cell>> rows = new ArrayList<>();
        for (XWPFTableRow row : table.getRows()) {
            List<TableBuilder.Cell> cells = new ArrayList<>();
            for (XWPFTableCell cell : row.getTableCells()) {
                cells.add(new TableBuilder.Cell(cell.getText(), gridSpanOf(cell)));
            }
            rows.add(cells);
        }
        TableBuilder.Result result = TableBuilder.build(rows);
        if (result.header().isEmpty() && result.rows().isEmpty()) {
            return null;
        }
        return new Block.Table(result.header(), result.rows(), 1, "");
    }

    /** 合并单元格的横跨列数；取不到就按 1。 */
    private int gridSpanOf(XWPFTableCell cell) {
        try {
            var tcPr = cell.getCTTc().getTcPr();
            if (tcPr != null && tcPr.isSetGridSpan() && tcPr.getGridSpan().getVal() != null) {
                return Math.max(1, tcPr.getGridSpan().getVal().intValue());
            }
        } catch (RuntimeException ignored) {
            // 结构异常时退回"一格一列"，不值得让整篇解析失败
        }
        return 1;
    }

    private int levelFromStyle(XWPFParagraph paragraph, XWPFDocument doc) {
        String styleId = paragraph.getStyleID();
        String name = styleName(paragraph, doc);
        for (String candidate : new String[]{name, styleId}) {
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            String normalized = candidate.toLowerCase(Locale.ROOT).replace(" ", "");
            if (normalized.equals("title")) {
                return 1;
            }
            Matcher matcher = HEADING_STYLE.matcher(candidate.replace(" ", ""));
            if (matcher.matches()) {
                return Integer.parseInt(matcher.group(1));
            }
            Matcher numeric = HEADING_STYLE_NUMERIC.matcher(normalized);
            if (numeric.matches() && styleId != null && isHeadingDefinition(doc, styleId)) {
                return Integer.parseInt(numeric.group(1));
            }
        }
        return 0;
    }

    /** 样式名：优先取样式定义里的 name（中文 Word 的 styleId 常常只是 "1"/"2"）。 */
    private String styleName(XWPFParagraph paragraph, XWPFDocument doc) {
        String styleId = paragraph.getStyleID();
        if (styleId == null || doc.getStyles() == null) {
            return null;
        }
        XWPFStyle style = doc.getStyles().getStyle(styleId);
        if (style == null) {
            return null;
        }
        return style.getName();
    }

    /** styleId 是纯数字时（"1"/"2"），只有样式名确实是 heading 才认，否则可能是普通样式。 */
    private boolean isHeadingDefinition(XWPFDocument doc, String styleId) {
        String name = styleNameById(doc, styleId);
        return name != null && HEADING_STYLE.matcher(name.replace(" ", "")).matches();
    }

    private String styleNameById(XWPFDocument doc, String styleId) {
        if (doc.getStyles() == null) {
            return null;
        }
        XWPFStyle style = doc.getStyles().getStyle(styleId);
        return style == null ? null : style.getName();
    }

    private int levelFromOutline(XWPFParagraph paragraph) {
        try {
            var pPr = paragraph.getCTP().getPPr();
            if (pPr != null && pPr.isSetOutlineLvl() && pPr.getOutlineLvl().getVal() != null) {
                return pPr.getOutlineLvl().getVal().intValue() + 1;
            }
        } catch (RuntimeException ignored) {
            // 同上：结构异常不影响整体解析
        }
        return 0;
    }

    private boolean isCodeStyle(XWPFParagraph paragraph, XWPFDocument doc) {
        String name = styleName(paragraph, doc);
        if (name != null) {
            String normalized = name.toLowerCase(Locale.ROOT);
            if (normalized.contains("code") || normalized.contains("代码") || normalized.contains("pre")) {
                return true;
            }
        }
        for (XWPFRun run : paragraph.getRuns()) {
            String font = run.getFontFamily();
            if (font != null) {
                String normalized = font.toLowerCase(Locale.ROOT);
                if (normalized.contains("consolas") || normalized.contains("courier") || normalized.contains("mono")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 全加粗 + 行短 + 不像句子 ⇒ 八成是没套样式的手工标题。 */
    private boolean looksLikeBoldHeading(XWPFParagraph paragraph, String text) {
        if (text.length() > HeadingHeuristics.MAX_HEADING_CHARS || HeadingHeuristics.endsWithSentencePunct(text)) {
            return false;
        }
        boolean any = false;
        for (XWPFRun run : paragraph.getRuns()) {
            if (run.text() == null || run.text().isBlank()) {
                continue;
            }
            any = true;
            if (!run.isBold()) {
                return false;
            }
        }
        return any;
    }

    private String indentOf(XWPFParagraph paragraph) {
        try {
            if (paragraph.getNumIlvl() != null) {
                int level = paragraph.getNumIlvl().intValue();
                return "  ".repeat(Math.max(0, Math.min(level, 3)));
            }
        } catch (RuntimeException ignored) {
            // 编号信息缺失时按无缩进处理
        }
        return "";
    }

    private String firstHeadingText(List<Block> blocks, ParseSource source) {
        for (Block block : blocks) {
            if (block instanceof Block.Heading h) {
                return h.text();
            }
        }
        return source.fileName() == null ? "" : source.fileName();
    }

    private String abbreviate(String text) {
        return text.length() <= 12 ? text : text.substring(0, 12) + "…";
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    /** 段落读取的中间结果：块（可能为空）+ 缺 alt 的图片数。 */
    private record ParsedParagraph(Block block, int imageWithoutAlt) {
    }
}
