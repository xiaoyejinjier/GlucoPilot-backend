package com.threadfit.glucopilot.ai.business.speech.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link SpeechTextSanitizer}：把 Markdown 回答变成可朗读的句子。 */
class SpeechTextSanitizerTest {

    @Test
    @DisplayName("空输入返回空串（调用方据此拒绝播报）")
    void blankInBlankOut() {
        assertThat(SpeechTextSanitizer.clean(null, 600)).isEmpty();
        assertThat(SpeechTextSanitizer.clean("   \n ", 600)).isEmpty();
    }

    @Test
    @DisplayName("标题井号与加粗星号不念出来")
    void stripsHeadingAndEmphasis() {
        assertThat(SpeechTextSanitizer.clean("## 结论\n**少吃**主食，多走路。", 600))
                .isEqualTo("结论。少吃主食，多走路");
    }

    @Test
    @DisplayName("表格整块丢掉：竖线念出来是噪音")
    void dropsTable() {
        String raw = "| 指标 | 目标 |\n| --- | --- |\n| 空腹 | 小于 7 |\n\n继续观察三天。";
        assertThat(SpeechTextSanitizer.clean(raw, 600)).isEqualTo("继续观察三天");
    }

    @Test
    @DisplayName("围栏代码块整块丢掉，行内代码保留内容")
    void dropsCodeBlockKeepsInline() {
        String raw = "先说结论。\n```java\nint a = 1;\n```\n再看 `mmol/L` 这个单位。";
        String cleaned = SpeechTextSanitizer.clean(raw, 600);
        assertThat(cleaned).contains("先说结论").contains("毫摩尔每升").doesNotContain("int a");
    }

    @Test
    @DisplayName("链接只留可见文字，不念 URL")
    void keepsLinkText() {
        assertThat(SpeechTextSanitizer.clean("详见[说明书](https://example.com/a)第 3 条。", 600))
                .isEqualTo("详见说明书第 3 条");
    }

    @Test
    @DisplayName("表情符号被清掉")
    void dropsEmoji() {
        assertThat(SpeechTextSanitizer.clean("血糖😀稳定🙂，继续保持。", 600)).isEqualTo("血糖稳定，继续保持");
    }

    @Test
    @DisplayName("超过上限按句截断，且结果不超过上限")
    void truncatesAtSentence() {
        String raw = "第一段比较长的一句话用来占位。".repeat(40);
        String cleaned = SpeechTextSanitizer.clean(raw, 50);
        assertThat(cleaned.length()).isLessThanOrEqualTo(50);
        assertThat(cleaned).endsWith("。");
    }

    @Test
    @DisplayName("没有句号的超长文本也保证不超限")
    void truncatesHardWhenNoFullStop() {
        String cleaned = SpeechTextSanitizer.clean("啊".repeat(1000), 30);
        assertThat(cleaned.length()).isEqualTo(30);
    }

    @Test
    @DisplayName("maxChars<=0 表示不截断")
    void noLimitWhenZero() {
        String raw = "甲。".repeat(400);
        assertThat(SpeechTextSanitizer.clean(raw, 0).length()).isGreaterThan(700);
    }

    @Test
    @DisplayName("列表符号去掉，内容保留")
    void stripsListMarks() {
        assertThat(SpeechTextSanitizer.clean("- 早餐前测血糖\n- 餐后两小时再测", 600))
                .isEqualTo("早餐前测血糖。餐后两小时再测");
    }
}
