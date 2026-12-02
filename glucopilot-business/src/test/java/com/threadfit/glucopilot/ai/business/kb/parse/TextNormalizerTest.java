package com.threadfit.glucopilot.ai.business.kb.parse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规范化是 hash 的输入，改一点就会让所有 chunk 重算向量，所以规则要有断言守着。
 */
class TextNormalizerTest {

    @Test
    @DisplayName("应去掉零宽字符、BOM 与软连字符")
    void stripsInvisibleCharacters() {
        String text = "\uFEFF用药\u200B提醒\u00AD如下";

        assertThat(TextNormalizer.normalize(text)).isEqualTo("用药提醒如下");
    }

    @Test
    @DisplayName("应把全角空格与制表符折叠成单个半角空格")
    void collapsesSpaces() {
        String text = "格列美脲\u3000\u3000  2mg\t每日一次";

        assertThat(TextNormalizer.normalize(text)).isEqualTo("格列美脲 2mg 每日一次");
    }

    @Test
    @DisplayName("应统一换行并折叠连续空行")
    void normalizesLineBreaks() {
        String text = "第一段\r\n\r\n\r\n第二段\r结尾";

        assertThat(TextNormalizer.normalize(text)).isEqualTo("第一段\n\n第二段\n结尾");
    }

    @Test
    @DisplayName("不转换全角标点：语义字符一律不动")
    void keepsFullWidthPunctuation() {
        String text = "空腹血糖（mmol/L）：7.0。";

        assertThat(TextNormalizer.normalize(text)).isEqualTo("空腹血糖（mmol/L）：7.0。");
    }

    @Test
    @DisplayName("字符数按码点计算")
    void charCountUsesCodePoints() {
        assertThat(TextNormalizer.charCount("血糖😀")).isEqualTo(3);
        assertThat(TextNormalizer.charCount(null)).isZero();
    }
}
