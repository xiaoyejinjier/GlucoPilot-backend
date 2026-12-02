package com.threadfit.glucopilot.ai.business.kb.parse;

import com.threadfit.glucopilot.ai.business.kb.parse.docx.DocxDocumentParser;
import com.threadfit.glucopilot.ai.business.kb.parse.markdown.MarkdownDocumentParser;
import com.threadfit.glucopilot.ai.business.kb.parse.pdf.PdfDocumentParser;
import com.threadfit.glucopilot.ai.business.kb.parse.txt.TxtDocumentParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 注册表是唯一的解析入口：格式判定、体积闸、以及"两个解析器抢同一格式"这类装配错误都在这里挡。
 */
class ParserRegistryTest {

    private final ParserRegistry registry = new ParserRegistry(List.of(
            new PdfDocumentParser(), new DocxDocumentParser(),
            new MarkdownDocumentParser(), new TxtDocumentParser()));

    private byte[] magic(String prefix, int total) {
        byte[] bytes = new byte[total];
        byte[] head = prefix.getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(head, 0, bytes, 0, head.length);
        for (int i = head.length; i < total; i++) {
            bytes[i] = 'x';
        }
        return bytes;
    }

    @Test
    @DisplayName("magic 优先于扩展名：内容是 PDF 但文件名是 .txt 时应判为 PDF")
    void magicWinsOverExtension() {
        ParseSource source = new ParseSource(magic("%PDF-1.7\n", 64), "假的.txt", "text/plain");

        assertThat(registry.detect(source)).isEqualTo(DocumentFormat.PDF);
    }

    @Test
    @DisplayName("zip 容器按 docx 处理")
    void detectsDocxByZipMagic() {
        ParseSource source = new ParseSource(magic("PK\u0003\u0004", 64), "a.docx", null);

        assertThat(registry.detect(source)).isEqualTo(DocumentFormat.DOCX);
    }

    @Test
    @DisplayName(".doc（OLE2 容器）应明确回 UNSUPPORTED_FORMAT 并提示另存为 docx/pdf")
    void rejectsLegacyDoc() {
        byte[] ole2 = new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0, 0, 0, 0};

        assertThatThrownBy(() -> registry.parse(new ParseSource(ole2, "a.doc", "application/msword")))
                .isInstanceOf(ParserException.class)
                .hasMessageContaining("docx")
                .extracting(e -> ((ParserException) e).code())
                .isEqualTo(ParseFailureCode.UNSUPPORTED_FORMAT);
    }

    @Test
    @DisplayName("HTML 应明确不支持")
    void rejectsHtml() {
        byte[] html = "<!DOCTYPE html><html><body>hi</body></html>".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> registry.parse(new ParseSource(html, "a.html", "text/html")))
                .isInstanceOf(ParserException.class)
                .extracting(e -> ((ParserException) e).code())
                .isEqualTo(ParseFailureCode.UNSUPPORTED_FORMAT);
    }

    @Test
    @DisplayName("超过 30MB 应报 TOO_LARGE")
    void rejectsTooLarge() {
        byte[] big = new byte[(int) ParserRegistry.MAX_BYTES + 1];

        assertThatThrownBy(() -> registry.parse(new ParseSource(big, "a.txt", "text/plain")))
                .isInstanceOf(ParserException.class)
                .extracting(e -> ((ParserException) e).code())
                .isEqualTo(ParseFailureCode.TOO_LARGE);
    }

    @Test
    @DisplayName("空内容应报 EMPTY_DOCUMENT")
    void rejectsEmpty() {
        assertThatThrownBy(() -> registry.parse(new ParseSource(new byte[0], "a.txt", "text/plain")))
                .isInstanceOf(ParserException.class)
                .extracting(e -> ((ParserException) e).code())
                .isEqualTo(ParseFailureCode.EMPTY_DOCUMENT);
    }

    @Test
    @DisplayName("同一格式注册两个解析器应在构造时失败")
    void rejectsDuplicateParser() {
        assertThatThrownBy(() -> new ParserRegistry(List.of(new TxtDocumentParser(), new TxtDocumentParser())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("注册了多个解析器");
    }

    @Test
    @DisplayName("无扩展名时用 media type 判定")
    void fallsBackToMediaType() {
        ParseSource source = new ParseSource("# 标题\n\n正文".getBytes(StandardCharsets.UTF_8), null, "text/markdown");

        assertThat(registry.detect(source)).isEqualTo(DocumentFormat.MARKDOWN);
    }

    @Test
    @DisplayName("md 走完整链路：判格式 → 解析 → 补 media type 警告")
    void parsesMarkdownThroughRegistry() {
        ParsedDocument doc = registry.parse(new ParseSource(
                "# 标题\n\n正文".getBytes(StandardCharsets.UTF_8), "a.md", "text/plain"));

        assertThat(doc.format()).isEqualTo(DocumentFormat.MARKDOWN);
        assertThat(doc.hasWarning(ParseWarning.Code.CONTENT_TYPE_MISMATCH)).isTrue();
    }

    @Test
    @DisplayName("标题层级应夹到 3 层以内")
    void clampsHeadingLevel() {
        assertThat(ParserRegistry.clampLevel(0)).isEqualTo(1);
        assertThat(ParserRegistry.clampLevel(2)).isEqualTo(2);
        assertThat(ParserRegistry.clampLevel(9)).isEqualTo(3);
    }
}
