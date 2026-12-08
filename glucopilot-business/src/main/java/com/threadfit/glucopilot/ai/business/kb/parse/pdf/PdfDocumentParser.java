package com.threadfit.glucopilot.ai.business.kb.parse.pdf;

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
import com.threadfit.glucopilot.ai.business.kb.parse.support.PdfTextExtractor;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * PDF 解析器。
 *
 * <h2>标题是怎么判出来的</h2>
 * 三个信号联合：<b>字号</b>（该行字号 ≥ 全文正文中位数 × 1.2）、<b>长度</b>（≤40 字）、
 * <b>句式</b>（不以句末标点结尾）。只靠字号会把封面标语当标题，只靠长度会把所有短句都当标题。
 * 带编号的行（「3.1 用药」「第三章」）额外加分——很多文档的三级标题与正文同字号，只加粗。
 *
 * <h2>为什么要在页边做页眉页脚剔除</h2>
 * 每页重复出现的页眉页脚（「控糖管理系统用户手册 V1.2」「第 3 页 / 共 12 页」）会被切成
 * 几十个内容相同的 chunk，它们既占 embedding 配额，又会在检索时把真正的内容挤掉。
 * 判定条件同时要求"在多页重复"与"字号小于正文"，避免误删重复的正文表格行。
 *
 * <h2>实测依据</h2>
 * {@code writeString(String, List<TextPosition>)} 回调的粒度是<b>一次一行</b>，
 * 且同一行 {@code TextPosition} 字号一致（用一页三档字号 18/13/9 的夹具验证过），
 * 所以这里可以放心地把"一次回调 = 一行"当前提。
 */
@Component
    /**
     * <p>PDF 解析：用 PDFBox 按行取出文本与字号，再判标题、去页眉页脚、合并跨页段落。</p>
     * <p>标题判定用"行字号 ≥ 正文中位数字号 × 1.2 且行短且不以句末标点结尾"，正则可编号只作加分项——
     * 纯正则判标题会把"1. 每日 1 次"这种正文编号误判成标题。
     * 页脚判定要同时满足"位置在页首/页尾 + 字号偏小 + 在多数页重复"，避免把正文里的小字当页脚删掉。</p>
     * <p>扫描页（整页字符数极少且有图像）不报失败，而是给 {@code NEEDS_OCR} 警告；
     * 若整篇都没有可提取文本，才抛 {@link ParseFailureCode#NEEDS_OCR}。</p>
     */
public class PdfDocumentParser implements DocumentParser {

    /** 页眉页脚字号上限：小于正文中位数的这个比例才算。 */
    private static final double FOOTER_SIZE_RATIO = 0.9;

    /** 多页重复多少次才算页眉页脚。 */
    private static final int FOOTER_MIN_REPEAT = 3;

    /** 一行少于这么多字，才可能是标题（或页脚页码）。 */
    private static final int SHORT_LINE_CHARS = 40;

    /** 页面文字少于这么多字符、且有图片 ⇒ 判为需要 OCR。 */
    private static final int OCR_MIN_CHARS = 20;

    private static final Pattern PAGE_NUMBER = Pattern.compile(
            "^(第\\s*\\d+\\s*页(\\s*/\\s*共\\s*\\d+\\s*页)?|\\d{1,4}(\\s*/\\s*\\d{1,4})?|page\\s+\\d+(\\s+of\\s+\\d+)?)$",
            Pattern.CASE_INSENSITIVE);

    private static final String SENTENCE_END = "。！？；.!?;:：";

    @Override
    /** {@inheritDoc} */
    public DocumentFormat format() {
        return DocumentFormat.PDF;
    }

    @Override
    /** {@inheritDoc} */
    /**
     * 本格式的实现要点：按行取文本与字号（{@code writeString} 回调是"一次一行"，
     * 每行字号唯一）→ 算正文字号中位数 → 判标题、去页眉页脚、合并跨页段落。
     * <p>扫描页不报失败，给 {@link ParseWarning.Code#NEEDS_OCR} 警告；
     * 整篇无文本才抛 {@link ParseFailureCode#NEEDS_OCR}。</p>
     * @param source 数据来源（`kb_doc_version.source_type`：UPLOAD / MANUAL / URL）
     */
    public ParsedDocument parse(ParseSource source) {
        long started = System.currentTimeMillis();
        try (PDDocument document = Loader.loadPDF(source.bytes())) {
            if (document.getNumberOfPages() == 0) {
                throw new ParserException(ParseFailureCode.EMPTY_DOCUMENT, "PDF 里没有任何页面");
            }
            List<PdfTextExtractor.PageText> pages = PdfTextExtractor.extract(document);
            return build(source, pages, started);
        } catch (ParserException e) {
            throw e;
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
            throw new ParserException(ParseFailureCode.CORRUPTED, "PDF 已加密，无法解析", e);
        } catch (Exception e) {
            throw new ParserException(ParseFailureCode.CORRUPTED,
                    "无法读取 PDF（文件可能损坏或不是真正的 PDF）", e);
        }
    }

    private ParsedDocument build(ParseSource source, List<PdfTextExtractor.PageText> pages, long started) {
        List<ParseWarning> warnings = new ArrayList<>();
        double bodySize = bodyMedianFontSize(pages);
        Map<String, Integer> repeats = countPageEdgeRepeats(pages);
        int removedEdges = 0;

        List<Candidate> candidates = new ArrayList<>();
        int skippedEmptyPages = 0;
        int ocrPages = 0;
        for (PdfTextExtractor.PageText page : pages) {
            if (page.chars() == 0) {
                skippedEmptyPages++;
            }
            if (page.chars() < OCR_MIN_CHARS && page.hasImages()) {
                ocrPages++;
            }
            List<PdfTextExtractor.Line> kept = stripPageEdges(page, repeats, bodySize);
            removedEdges += page.lines().size() - kept.size();
            for (PdfTextExtractor.Line line : kept) {
                boolean heading = isHeadingLine(line, bodySize);
                candidates.add(new Candidate(page.pageNum(), line, heading));
            }
        }

        if (removedEdges > 0) {
            warnings.add(ParseWarning.of(ParseWarning.Code.FOOTER_REMOVED,
                    "已剔除 " + removedEdges + " 处重复的页眉页脚"));
        }
        boolean needsOcr = ocrPages > 0;
        if (needsOcr) {
            warnings.add(ParseWarning.of(ParseWarning.Code.NEEDS_OCR,
                    ocrPages + " 页几乎没有可提取文字，需要 OCR 才能检索"));
        }
        if (candidates.isEmpty()) {
            throw new ParserException(needsOcr ? ParseFailureCode.NEEDS_OCR : ParseFailureCode.EMPTY_DOCUMENT,
                    needsOcr ? "PDF 是扫描件，需要 OCR 后才能解析" : "PDF 里没有可提取的文字");
        }

        double maxHeadingSize = candidates.stream()
                .filter(c -> c.heading)
                .mapToDouble(c -> c.line.fontSize())
                .max()
                .orElse(0d);

        List<Block> blocks = new ArrayList<>();
        int headings = 0;
        int chars = 0;
        int heuristicHeadings = 0;
        ParagraphBuffer paragraph = new ParagraphBuffer();
        int currentPage = 0;
        for (Candidate candidate : candidates) {
            if (candidate.pageNum != currentPage) {
                if (currentPage != 0) {
                    // 页尾段落跨页续接：上一页最后一句没有句末标点 ⇒ 不急着落块
                    blocks.addAll(paragraph.drainUnlessOpen());
                    blocks.add(new Block.PageBreak(candidate.pageNum));
                }
                currentPage = candidate.pageNum;
            }
            if (candidate.heading) {
                blocks.addAll(paragraph.drain());
                int level = levelOf(candidate.line, maxHeadingSize);
                if (!HeadingHeuristics.looksNumbered(candidate.line.text())) {
                    heuristicHeadings++;
                }
                blocks.add(new Block.Heading(ParserRegistry.clampLevel(level), candidate.line.text(),
                        candidate.pageNum, HeadingHeuristics.looksNumbered(candidate.line.text())));
                headings++;
                chars += candidate.line.text().length();
                continue;
            }
            paragraph.append(candidate.line.text(), candidate.pageNum);
            chars += candidate.line.text().length();
            if (endsSentence(candidate.line.text())) {
                blocks.addAll(paragraph.drain());
            }
        }
        blocks.addAll(paragraph.drain());

        if (heuristicHeadings > 0) {
            warnings.add(ParseWarning.of(ParseWarning.Code.HEADING_HEURISTIC,
                    heuristicHeadings + " 个标题是按字号/长度猜出来的，不是文档显式声明"));
        }
        if (headings == 0) {
            warnings.add(ParseWarning.of(ParseWarning.Code.NO_HEADINGS,
                    "没有识别出标题，切片将按长度进行"));
        }

        ParseStats stats = new ParseStats(pages.size(), headings, blocks.size(), chars, skippedEmptyPages,
                needsOcr, ocrPages, null, TextNormalizer.VERSION, System.currentTimeMillis() - started);
        String title = firstHeading(blocks, source);
        return new ParsedDocument(title, DocumentFormat.PDF, blocks, stats, warnings);
    }

    /**
     * 正文中位字号：把所有行的字号当作样本取中位数。
     * 用中位数而不是众数：正文可能有多档字号（脚注、图注），中位数比众数更稳。
     */
    private double bodyMedianFontSize(List<PdfTextExtractor.PageText> pages) {
        List<Double> sizes = new ArrayList<>();
        for (PdfTextExtractor.PageText page : pages) {
            for (PdfTextExtractor.Line line : page.lines()) {
                sizes.add((double) line.fontSize());
            }
        }
        double median = HeadingHeuristics.median(sizes);
        return median > 0 ? median : 10d;
    }

    /** 统计页首/页尾行文本在多少页里重复出现。 */
    private Map<String, Integer> countPageEdgeRepeats(List<PdfTextExtractor.PageText> pages) {
        Map<String, Integer> repeats = new HashMap<>();
        for (PdfTextExtractor.PageText page : pages) {
            List<String> edges = new ArrayList<>(2);
            if (!page.lines().isEmpty()) {
                edges.add(page.lines().get(0).text());
                edges.add(page.lines().get(page.lines().size() - 1).text());
            }
            for (String edge : edges) {
                repeats.merge(edge, 1, Integer::sum);
            }
        }
        return repeats;
    }

    /** 去掉页首/页尾的页眉页脚与孤立页码行。 */
    private List<PdfTextExtractor.Line> stripPageEdges(PdfTextExtractor.PageText page,
                                                       Map<String, Integer> repeats, double bodySize) {
        List<PdfTextExtractor.Line> lines = new ArrayList<>(page.lines());
        if (lines.isEmpty()) {
            return lines;
        }
        if (isEdgeNoise(lines.get(0), repeats, bodySize)) {
            lines.remove(0);
        }
        if (!lines.isEmpty() && isEdgeNoise(lines.get(lines.size() - 1), repeats, bodySize)) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    private boolean isEdgeNoise(PdfTextExtractor.Line line, Map<String, Integer> repeats, double bodySize) {
        if (PAGE_NUMBER.matcher(line.text().trim()).matches()) {
            return true;
        }
        int repeat = repeats.getOrDefault(line.text(), 1);
        return repeat >= FOOTER_MIN_REPEAT && line.fontSize() > 0 && line.fontSize() < bodySize * FOOTER_SIZE_RATIO;
    }

    private boolean isHeadingLine(PdfTextExtractor.Line line, double bodySize) {
        String text = line.text();
        if (text.length() > SHORT_LINE_CHARS) {
            return false;
        }
        if (endsSentence(text)) {
            return false;
        }
        if (HeadingHeuristics.looksNumbered(text)) {
            return true;
        }
        return line.fontSize() > 0 && bodySize > 0
                && line.fontSize() >= bodySize * HeadingHeuristics.SIZE_RATIO;
    }

    private int levelOf(PdfTextExtractor.Line line, double maxHeadingSize) {
        int numbered = HeadingHeuristics.levelFromNumbering(line.text());
        if (numbered > 0) {
            return numbered;
        }
        if (maxHeadingSize <= 0) {
            return 1;
        }
        return HeadingHeuristics.levelFor(line.fontSize(), maxHeadingSize);
    }

    private boolean endsSentence(String text) {
        if (text.isEmpty()) {
            return false;
        }
        return SENTENCE_END.indexOf(text.charAt(text.length() - 1)) >= 0;
    }

    private String firstHeading(List<Block> blocks, ParseSource source) {
        for (Block block : blocks) {
            if (block instanceof Block.Heading h) {
                return h.text();
            }
        }
        return source.fileName() == null ? "" : source.fileName();
    }

    /** 行候选：用于先算最大标题字号，再决定层级。 */
    private record Candidate(int pageNum, PdfTextExtractor.Line line, boolean heading) {
    }

    /** 段落缓冲：把连续的行粘成一个段落，遇到句末标点才落块。 */
    private static final class ParagraphBuffer {

        private final StringBuilder text = new StringBuilder();
        private int pageNum;

        void append(String line, int page) {
            if (text.length() == 0) {
                pageNum = page;
            } else {
                text.append(' ');
            }
            text.append(line);
        }

        /** 全部落块（含"最后一句没有句末标点"的情况）。 */
        List<Block> drain() {
            if (text.length() == 0) {
                return List.of();
            }
            Block block = new Block.Paragraph(TextNormalizer.normalizeLine(text.toString()), pageNum, "");
            text.setLength(0);
            return List.of(block);
        }

        /** 只有上一段"明显跨页"（结尾没有句末标点）时才保留，交给下一页继续粘。 */
        List<Block> drainUnlessOpen() {
            if (text.length() == 0) {
                return List.of();
            }
            char last = text.charAt(text.length() - 1);
            if ("。！？；.!?;".indexOf(last) >= 0) {
                return drain();
            }
            return List.of();
        }
    }
}
