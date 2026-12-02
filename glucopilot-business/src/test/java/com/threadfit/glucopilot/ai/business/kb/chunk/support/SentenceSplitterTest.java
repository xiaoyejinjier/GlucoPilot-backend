package com.threadfit.glucopilot.ai.business.kb.chunk.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 句号切分是切片的断点来源：把「7.0mmol/L」切成两半，切出来的块就读不懂了。
 */
class SentenceSplitterTest {

    @Test
    @DisplayName("小数点不应当成句末")
    void keepsDecimalNumbers() {
        assertThat(SentenceSplitter.split("空腹 7.0mmol/L，餐后 11.2mmol/L。"))
                .containsExactly("空腹 7.0mmol/L，餐后 11.2mmol/L。");
    }

    @Test
    @DisplayName("中文句末标点应切出多句")
    void splitsChineseSentences() {
        assertThat(SentenceSplitter.split("第一句。第二句！第三句？"))
                .containsExactly("第一句。", "第二句！", "第三句？");
    }

    @Test
    @DisplayName("英文句号后跟空格才算句末")
    void splitsEnglishSentences() {
        assertThat(SentenceSplitter.split("Take it twice a day. Avoid alcohol."))
                .containsExactly("Take it twice a day.", "Avoid alcohol.");
    }

    @Test
    @DisplayName("超长句优先在逗号处断，不切断词")
    void cutsAtWeakBreakpoint() {
        String text = "一二三四五六七八九十，十一十二十三十四十五十六十七十八十九二十";

        // 上限 14 ⇒ 回退窗口是 [8, 14]，第 11 个字符（下标 10）的逗号落在窗口内
        int cut = SentenceSplitter.cutIndex(text, 14);

        assertThat(cut).isLessThanOrEqualTo(14);
        assertThat(text.substring(0, cut)).endsWith("，");
    }

    @Test
    @DisplayName("没有断点时按上限硬切")
    void hardCutsWithoutBreakpoint() {
        String text = "a".repeat(300);

        assertThat(SentenceSplitter.cutIndex(text, 100)).isEqualTo(100);
    }

    @Test
    @DisplayName("token 估算：中文 1/字、英文 0.25/字符")
    void estimatesTokens() {
        assertThat(ChunkTokens.estimate("血糖监测")).isEqualTo(4);
        assertThat(ChunkTokens.estimate("abcd")).isEqualTo(1);
        assertThat(ChunkTokens.estimate("")).isZero();
    }
}
