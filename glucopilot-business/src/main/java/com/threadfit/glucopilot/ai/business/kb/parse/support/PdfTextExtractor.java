package com.threadfit.glucopilot.ai.business.kb.parse.support;

import com.threadfit.glucopilot.ai.business.kb.parse.ParseFailureCode;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserException;
import com.threadfit.glucopilot.ai.business.kb.parse.TextNormalizer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * PDF 文本抽取：把每一页拆成"一行 + 该行字号"。
 *
 * <h2>为什么按行取字号</h2>
 * PDF 没有"标题"概念，只有"某个字形用多大字号画在哪个坐标"。要判断标题，
 * 唯一可靠的信号就是<b>字号明显大于正文</b>。实测（见 {@code PdfDocumentParser} 注释）
 * PDFBox 的 {@code writeString(String, List<TextPosition>)} 回调是<b>一次一行</b>，
 * 且同一行的 {@code TextPosition} 字号一致，所以这里可以直接取众数当行字号。
 *
 * <h2>为什么保留 {@code hasImages}</h2>
 * 扫描件的特征是"整页几乎没有文字，但有图片"。只有把"有没有图"一起带出来，
 * 上层才能区分"这一页是空白页"（可以跳过）与"这一页需要 OCR"（要转人工/OCR 链路）。
 */
public final class PdfTextExtractor {

    /** 一行文本 + 该行字号。 */
    public record Line(String text, float fontSize) {
    }

    /** 一页的抽取结果。 */
    public record PageText(int pageNum, List<Line> lines, boolean hasImages) {

        /** 该页提取到的字符数（用于判空页与 OCR）。 */
        public int chars() {
            return lines.stream().mapToInt(l -> l.text().length()).sum();
        }
    }

    private PdfTextExtractor() {
    }

    /**
     * 逐页抽取。
     *
     * @throws ParserException 加密或损坏的 PDF
     * @param document 解析结果（块序列 + 统计 + 警告）
     */
    public static List<PageText> extract(PDDocument document) {
        List<PageText> pages = new ArrayList<>();
        int pageCount = document.getNumberOfPages();
        for (int i = 1; i <= pageCount; i++) {
            Collector collector = new Collector();
            collector.setSortByPosition(true);
            collector.setStartPage(i);
            collector.setEndPage(i);
            try {
                collector.getText(document);
            } catch (IOException e) {
                throw new ParserException(ParseFailureCode.CORRUPTED,
                        "第 " + i + " 页无法提取文字（文件可能损坏）", e);
            }
            PDPage page = document.getPage(i - 1);
            pages.add(new PageText(i, collector.lines, hasImages(page)));
        }
        return pages;
    }

    private static boolean hasImages(PDPage page) {
        try {
            return page.getResources() != null && page.getResources().getXObjectNames().iterator().hasNext();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 一行一行的收集器。 */
    private static final class Collector extends PDFTextStripper {

        private final List<Line> lines = new ArrayList<>();

        @Override
        /**
         * {@inheritDoc}
         * @param text 待处理文本（已规范化或待规范化，按方法说明）
         * @param positions PDF 文本片段（含字号，用于按行判定标题）
         */
        protected void writeString(String text, List<TextPosition> positions) {
            String line = TextNormalizer.normalizeLine(text);
            if (line.isEmpty()) {
                return;
            }
            lines.add(new Line(line, dominantFontSize(positions)));
        }

        /** 取该行出现次数最多的字号（四舍五入到 0.5pt，避免同一字号被浮点误差拆成两组）。 */
        private float dominantFontSize(List<TextPosition> positions) {
            if (positions == null || positions.isEmpty()) {
                return 0f;
            }
            Map<Float, Integer> counts = new HashMap<>();
            for (TextPosition position : positions) {
                float rounded = Math.round(position.getFontSizeInPt() * 2f) / 2f;
                counts.merge(rounded, 1, Integer::sum);
            }
            return counts.entrySet().stream()
                    .max(Map.Entry.<Float, Integer>comparingByValue()
                            .thenComparing(Map.Entry.comparingByKey()))
                    .map(Map.Entry::getKey)
                    .orElse(0f);
        }
    }
}
