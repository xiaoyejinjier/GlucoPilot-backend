package com.threadfit.glucopilot.ai.business.kb.parse.pdf;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseFailureCode;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParsedDocument;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PDF 用 PDFBox 现场生成夹具：标题靠字号、页脚靠"多页重复 + 小字号"，
 * 这两条规则必须有正反例，否则要么漏剔页脚，要么把正文删掉。
 */
class PdfDocumentParserTest {

    private final PdfDocumentParser parser = new PdfDocumentParser();

    /**
     * 生成一份三页 PDF：第一页有 18pt 标题，每页一行 10pt 正文，可选每页 8pt 页脚。
     */
    private byte[] sample(int pages, boolean footer) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            for (int page = 1; page <= pages; page++) {
                PDPage pdPage = new PDPage(PDRectangle.A4);
                doc.addPage(pdPage);
                try (PDPageContentStream cs = new PDPageContentStream(doc, pdPage)) {
                    if (page == 1) {
                        writeText(cs, Standard14Fonts.FontName.HELVETICA_BOLD, 18, 720, "Chapter 3 Medication");
                    }
                    writeText(cs, Standard14Fonts.FontName.HELVETICA, 10, 680,
                            "Metformin twice a day after meals.");
                    if (footer) {
                        writeText(cs, Standard14Fonts.FontName.HELVETICA, 8, 40, "User Manual v1.2");
                    }
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private void writeText(PDPageContentStream cs, Standard14Fonts.FontName font, float size, float y,
                           String text) throws Exception {
        cs.beginText();
        cs.setFont(new PDType1Font(font), size);
        cs.newLineAtOffset(72, y);
        cs.showText(text);
        cs.endText();
    }

    @Test
    @DisplayName("大字号短行应识别为标题，正文成为一个段落")
    void detectsHeadingByFontSize() throws Exception {
        ParsedDocument doc = parser.parse(new ParseSource(sample(3, true), "manual.pdf", "application/pdf"));

        assertThat(doc.stats().pages()).isEqualTo(3);
        assertThat(doc.headingCount()).isEqualTo(1);
        Block.Heading heading = (Block.Heading) doc.blocks().get(0);
        assertThat(heading.text()).isEqualTo("Chapter 3 Medication");
        assertThat(heading.level()).isEqualTo(1);
        assertThat(doc.plainText()).contains("Metformin twice a day after meals.");
    }

    @Test
    @DisplayName("多页重复的小字号页脚应被剔除并给出警告")
    void removesRepeatedFooter() throws Exception {
        ParsedDocument doc = parser.parse(new ParseSource(sample(3, true), "manual.pdf", "application/pdf"));

        assertThat(doc.hasWarning(ParseWarning.Code.FOOTER_REMOVED)).isTrue();
        assertThat(doc.plainText()).doesNotContain("User Manual v1.2");
    }

    @Test
    @DisplayName("不到三页时不剔页脚：只有 1~2 次出现可能就是正文")
    void keepsFooterWhenRare() throws Exception {
        ParsedDocument doc = parser.parse(new ParseSource(sample(2, true), "manual.pdf", "application/pdf"));

        assertThat(doc.plainText()).contains("User Manual v1.2");
        assertThat(doc.hasWarning(ParseWarning.Code.FOOTER_REMOVED)).isFalse();
    }

    @Test
    @DisplayName("页与页之间应有分页标记，便于算 page_from/page_to")
    void emitsPageBreaks() throws Exception {
        ParsedDocument doc = parser.parse(new ParseSource(sample(3, false), "manual.pdf", "application/pdf"));

        assertThat(doc.blocks()).filteredOn(Block.PageBreak.class::isInstance)
                .extracting(Block::pageNum)
                .contains(2, 3);
    }

    @Test
    @DisplayName("只有图片没有文字的页应报 NEEDS_OCR（不算解析失败，但要转 OCR）")
    void detectsScannedPdf() throws Exception {
        byte[] scanned;
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                BufferedImage image = new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB);
                PDImageXObject xObject = LosslessFactory.createFromImage(doc, image);
                cs.drawImage(xObject, 100, 500, 120, 120);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            scanned = out.toByteArray();
        }

        assertThatThrownBy(() -> parser.parse(new ParseSource(scanned, "scan.pdf", "application/pdf")))
                .isInstanceOf(ParserException.class)
                .extracting(e -> ((ParserException) e).code())
                .isEqualTo(ParseFailureCode.NEEDS_OCR);
    }

    @Test
    @DisplayName("不是 PDF 的字节应报 CORRUPTED")
    void rejectsCorrupted() {
        assertThatThrownBy(() -> parser.parse(new ParseSource("%PDF-broken".getBytes(StandardCharsets.UTF_8),
                "a.pdf", "application/pdf")))
                .isInstanceOf(ParserException.class)
                .extracting(e -> ((ParserException) e).code())
                .isEqualTo(ParseFailureCode.CORRUPTED);
    }
}
