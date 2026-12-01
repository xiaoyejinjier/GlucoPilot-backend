package com.threadfit.glucopilot.ai.business.kb.parse.docx;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseFailureCode;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParsedDocument;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserException;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * docx 用 POI 现场生成夹具：不依赖仓库里的大文件，也让"标题样式 vs 加粗猜测"这类判断有可复现的输入。
 */
class DocxDocumentParserTest {

    private final DocxDocumentParser parser = new DocxDocumentParser();

    private ParsedDocument parse(XWPFDocument document) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        document.write(out);
        document.close();
        return parser.parse(new ParseSource(out.toByteArray(), "guide.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
    }

    @Test
    @DisplayName("标题样式应识别为标题，正文应为一个段落")
    void parsesHeadingStyle() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFParagraph heading = doc.createParagraph();
            heading.setStyle("Heading1");
            heading.createRun().setText("第三章 用药管理");
            XWPFParagraph body = doc.createParagraph();
            body.createRun().setText("格列美脲每日一次，早餐后服用。");

            ParsedDocument parsed = parse(doc);

            assertThat(parsed.headingCount()).isEqualTo(1);
            Block.Heading block = (Block.Heading) parsed.blocks().get(0);
            assertThat(block.text()).isEqualTo("第三章 用药管理");
            assertThat(block.level()).isEqualTo(1);
            assertThat(parsed.title()).isEqualTo("第三章 用药管理");
            assertThat(parsed.plainText()).contains("格列美脲每日一次");
        }
    }

    @Test
    @DisplayName("表格应保留表头与数据行，合并单元格展开成等宽")
    void parsesTableWithGridSpan() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFTable table = doc.createTable(2, 3);
            XWPFTableCell merged = table.getRow(0).getCell(0);
            merged.setText("常用降糖药");
            var tcPr = merged.getCTTc().isSetTcPr() ? merged.getCTTc().getTcPr() : merged.getCTTc().addNewTcPr();
            tcPr.addNewGridSpan().setVal(BigInteger.valueOf(2));
            table.getRow(0).getCell(1).setText("");
            table.getRow(1).getCell(0).setText("格列美脲");
            table.getRow(1).getCell(1).setText("磺脲类");
            table.getRow(1).getCell(2).setText("2mg");

            ParsedDocument parsed = parse(doc);

            Block.Table block = (Block.Table) parsed.blocks().stream()
                    .filter(Block.Table.class::isInstance).findFirst().orElseThrow();
            // createTable(2, 3) + 首格横跨 2 列 ⇒ 视觉上是 4 列；表头内容应被复制到被占的两格
            assertThat(block.header()).hasSize(4);
            assertThat(block.header().get(0)).isEqualTo("常用降糖药");
            assertThat(block.header().get(1)).isEqualTo("常用降糖药");
            assertThat(block.rows()).hasSize(1);
            assertThat(block.rows().get(0)).startsWith("格列美脲", "磺脲类", "2mg");
        }
    }

    @Test
    @DisplayName("没有套样式但整段加粗且行短，应猜成三级标题并给出警告")
    void guessesBoldHeading() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFParagraph paragraph = doc.createParagraph();
            XWPFRun run = paragraph.createRun();
            run.setBold(true);
            run.setText("血糖监测频率");
            doc.createParagraph().createRun().setText("建议每周至少监测三次。");

            ParsedDocument parsed = parse(doc);

            assertThat(parsed.hasWarning(ParseWarning.Code.HEADING_HEURISTIC)).isTrue();
            Block.Heading heading = (Block.Heading) parsed.blocks().get(0);
            assertThat(heading.level()).isEqualTo(3);
        }
    }

    @Test
    @DisplayName("空 docx 应报 EMPTY_DOCUMENT")
    void rejectsEmptyDocument() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph();

            assertThatThrownBy(() -> parse(doc))
                    .isInstanceOf(ParserException.class)
                    .extracting(e -> ((ParserException) e).code())
                    .isEqualTo(ParseFailureCode.EMPTY_DOCUMENT);
        }
    }

    @Test
    @DisplayName("不是 docx 的字节应报 CORRUPTED 而不是抛未捕获异常")
    void rejectsCorrupted() {
        assertThatThrownBy(() -> parser.parse(new ParseSource("not a zip".getBytes(StandardCharsets.UTF_8),
                "a.docx", null)))
                .isInstanceOf(ParserException.class)
                .extracting(e -> ((ParserException) e).code())
                .isEqualTo(ParseFailureCode.CORRUPTED);
    }
}
