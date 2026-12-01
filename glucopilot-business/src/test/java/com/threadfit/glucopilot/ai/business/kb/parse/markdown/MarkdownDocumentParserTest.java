package com.threadfit.glucopilot.ai.business.kb.parse.markdown;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParsedDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Markdown 是知识库的第一个试点格式：结构显式，最容易把"结构还原对不对"单独测干净。
 */
class MarkdownDocumentParserTest {

    private final MarkdownDocumentParser parser = new MarkdownDocumentParser();

    private ParsedDocument parse(String markdown) {
        return parser.parse(new ParseSource(markdown.getBytes(StandardCharsets.UTF_8), "guide.md", "text/markdown"));
    }

    @Test
    @DisplayName("应识别 ATX 标题与段落，并把首个一级标题当作文档标题")
    void parsesHeadingsAndParagraphs() {
        ParsedDocument doc = parse("""
                # 用户手册

                这是第一段。

                ## 绑定设备

                打开蓝牙后点击扫描。
                """);

        assertThat(doc.title()).isEqualTo("用户手册");
        assertThat(doc.headingCount()).isEqualTo(2);
        assertThat(doc.blocks()).extracting(Block::getClass)
                .containsExactly(Block.Heading.class, Block.Paragraph.class,
                        Block.Heading.class, Block.Paragraph.class);
    }

    @Test
    @DisplayName("代码块里的井号与竖线不应被当成标题和表格")
    void respectsFencedCode() {
        ParsedDocument doc = parse("""
                # 示例

                ```java
                // # 这不是标题
                int a = 1; // a | b
                ```
                """);

        assertThat(doc.headingCount()).isEqualTo(1);
        assertThat(doc.blocks()).anySatisfy(block -> {
            assertThat(block).isInstanceOf(Block.Code.class);
            Block.Code code = (Block.Code) block;
            assertThat(code.lang()).isEqualTo("java");
            assertThat(code.text()).contains("// # 这不是标题");
        });
    }

    @Test
    @DisplayName("GFM 表格应识别表头与数据行，且行宽与表头一致")
    void parsesTable() {
        ParsedDocument doc = parse("""
                # 剂量表

                | 药品 | 类别 | 剂量 |
                | --- | --- | --- |
                | 格列美脲 | 磺脲类 | 2mg |
                | 二甲双胍 | 双胍类 |
                """);

        Block.Table table = (Block.Table) doc.blocks().stream()
                .filter(Block.Table.class::isInstance).findFirst().orElseThrow();
        assertThat(table.header()).containsExactly("药品", "类别", "剂量");
        assertThat(table.rows()).hasSize(2);
        assertThat(table.rows().get(1)).containsExactly("二甲双胍", "双胍类", "");
    }

    @Test
    @DisplayName("列表项应保留缩进与列表符号")
    void parsesListItems() {
        ParsedDocument doc = parse("""
                # 步骤

                1. 打开小程序
                2. 进入「我的」
                  - 绑定设备
                """);

        assertThat(doc.blocks()).filteredOn(Block.Paragraph.class::isInstance)
                .extracting(block -> ((Block.Paragraph) block).text())
                .contains("1. 打开小程序", "2. 进入「我的」", "- 绑定设备");
    }

    @Test
    @DisplayName("setext 标题（=== / ---）应被识别，且不被当成列表或表格分隔")
    void parsesSetextHeading() {
        ParsedDocument doc = parse("""
                使用说明
                =======

                正文。
                """);

        assertThat(doc.headingCount()).isEqualTo(1);
        assertThat(doc.title()).isEqualTo("使用说明");
    }

    @Test
    @DisplayName("没有标题时应给出 NO_HEADINGS 警告")
    void warnsWhenNoHeading() {
        ParsedDocument doc = parse("只有正文，没有任何标题。");

        assertThat(doc.headingCount()).isZero();
        assertThat(doc.hasWarning(ParseWarning.Code.NO_HEADINGS)).isTrue();
    }

    @Test
    @DisplayName("图片缺替代文本时应记 IMAGE_WITHOUT_ALT")
    void warnsImageWithoutAlt() {
        ParsedDocument doc = parse("""
                # 图

                ![](https://example.com/a.png)
                """);

        assertThat(doc.blocks()).anySatisfy(block -> assertThat(block).isInstanceOf(Block.ImageRef.class));
        assertThat(doc.hasWarning(ParseWarning.Code.IMAGE_WITHOUT_ALT)).isTrue();
    }

    @Test
    @DisplayName("非 UTF-8 的 md 应按 GBK 回退并给出警告")
    void fallsBackToGbk() {
        byte[] gbk = "血糖记录：空腹 7.0".getBytes(Charset.forName("GBK"));

        ParsedDocument doc = parser.parse(new ParseSource(gbk, "note.md", "text/markdown"));

        assertThat(doc.plainText()).contains("空腹 7.0");
        assertThat(doc.hasWarning(ParseWarning.Code.ENCODING_FALLBACK)).isTrue();
        assertThat(doc.stats().charset()).isEqualTo("GBK");
    }
}
