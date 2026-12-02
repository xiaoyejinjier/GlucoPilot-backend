package com.threadfit.glucopilot.ai.business.kb.parse.txt;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseFailureCode;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParsedDocument;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 纯文本是最容易被忽略的格式：没有结构可依赖，所以"不乱猜"和"编码不出错"就是全部要求。
 */
class TxtDocumentParserTest {

    private final TxtDocumentParser parser = new TxtDocumentParser();

    @Test
    @DisplayName("空行分段，段内换行折叠成空格")
    void splitsParagraphs() {
        String text = "第一段第一行\n第一段第二行\n\n第二段\n";

        ParsedDocument doc = parser.parse(new ParseSource(text.getBytes(StandardCharsets.UTF_8), "a.txt", "text/plain"));

        assertThat(doc.blocks()).hasSize(2);
        assertThat(((Block.Paragraph) doc.blocks().get(0)).text()).isEqualTo("第一段第一行 第一段第二行");
        assertThat(doc.headingCount()).isZero();
    }

    @Test
    @DisplayName("GBK 文件应回退成功并给出警告")
    void decodesGbk() {
        byte[] gbk = "空腹血糖 7.0mmol/L".getBytes(Charset.forName("GBK"));

        ParsedDocument doc = parser.parse(new ParseSource(gbk, "a.txt", "text/plain"));

        assertThat(doc.plainText()).isEqualTo("空腹血糖 7.0mmol/L");
        assertThat(doc.hasWarning(ParseWarning.Code.ENCODING_FALLBACK)).isTrue();
    }

    @Test
    @DisplayName("空白文档应报 EMPTY_DOCUMENT")
    void rejectsEmpty() {
        assertThatThrownBy(() -> parser.parse(new ParseSource(new byte[0], "a.txt", "text/plain")))
                .isInstanceOf(ParserException.class)
                .extracting(e -> ((ParserException) e).code())
                .isEqualTo(ParseFailureCode.EMPTY_DOCUMENT);
    }

    @Test
    @DisplayName("含 NUL 的二进制内容应报 CORRUPTED")
    void rejectsBinary() {
        byte[] binary = new byte[]{'a', 0, 'b', 1, 2, 3};

        assertThatThrownBy(() -> parser.parse(new ParseSource(binary, "a.txt", "text/plain")))
                .isInstanceOf(ParserException.class)
                .extracting(e -> ((ParserException) e).code())
                .isEqualTo(ParseFailureCode.CORRUPTED);
    }
}
