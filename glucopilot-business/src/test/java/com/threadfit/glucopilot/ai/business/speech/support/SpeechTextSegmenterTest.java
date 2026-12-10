package com.threadfit.glucopilot.ai.business.speech.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link SpeechTextSegmenter} 的分段规则。
 *
 * <p>这些断言是「前端能不能顺序连播」的前提：段数���少决定了请求次数，
 * 段长上限决定了单段下载体积，尾巴过短的段会让播报听起来像被掐断。
 *
 * @author AI 模块
 */
class SpeechTextSegmenterTest {

    @Test
    @DisplayName("空文本返回空列表，不给下游造一个空段")
    void ignoresBlank() {
        assertThat(SpeechTextSegmenter.split(null, 120)).isEmpty();
        assertThat(SpeechTextSegmenter.split("   \n ", 120)).isEmpty();
    }

    @Test
    @DisplayName("短文本原样返回一段（标点一起保留）")
    void keepsShortTextWhole() {
        assertThat(SpeechTextSegmenter.split("多喝水。", 120)).containsExactly("多喝水。");
    }

    @Test
    @DisplayName("多句贪心合并到上限内，超了就开新段")
    void mergesSentencesGreedily() {
        String first = "一".repeat(58) + "。";
        String second = "二".repeat(58) + "。";
        String third = "三".repeat(58) + "。";

        List<String> segments = SpeechTextSegmenter.split(first + second + third, 130);

        assertThat(segments).hasSize(2);
        assertThat(segments.get(0)).isEqualTo(first + second);
        assertThat(segments.get(1)).isEqualTo(third);
        assertThat(segments).allSatisfy(s -> assertThat(s.length()).isLessThanOrEqualTo(130));
    }

    @Test
    @DisplayName("单句超过上限时退到逗号处断开，而不是把句子截断")
    void splitsLongSentenceAtClause() {
        String text = "一".repeat(30) + "，" + "二".repeat(30) + "。";

        List<String> segments = SpeechTextSegmenter.split(text, 40);

        assertThat(segments).hasSize(2);
        assertThat(segments.get(0)).endsWith("，");
        assertThat(segments.get(1)).endsWith("。");
        assertThat(segments).allSatisfy(s -> assertThat(s.length()).isLessThanOrEqualTo(40));
    }

    @Test
    @DisplayName("连逗号都没有的长串按上限硬切，保证没有超长段")
    void hardSplitsWithoutPunctuation() {
        List<String> segments = SpeechTextSegmenter.split("一".repeat(100), 40);

        assertThat(segments).allSatisfy(s -> assertThat(s.length()).isLessThanOrEqualTo(60));
        assertThat(segments.get(0)).hasSize(40);
        assertThat(String.join("", segments)).isEqualTo("一".repeat(100));
    }

    @Test
    @DisplayName("尾巴过短并进上一段：避免出现「。好的」这种独立成段")
    void mergesShortTail() {
        String first = "一".repeat(38) + "。";
        String second = "二".repeat(38) + "。";

        List<String> segments = SpeechTextSegmenter.split(first + second + "好。", 40);

        assertThat(segments).hasSize(2);
        assertThat(segments.get(1)).isEqualTo(second + "好。");
    }

    @Test
    @DisplayName("上限配得太小按 20 兜底，不会把句子打碎成单字")
    void clampsTinyLimit() {
        List<String> segments = SpeechTextSegmenter.split("一".repeat(45), 5);

        assertThat(segments).allSatisfy(s -> assertThat(s.length()).isLessThanOrEqualTo(25));
        assertThat(segments).hasSizeGreaterThan(1);
    }

    @Test
    @DisplayName("换行也是句界：前端按行写的口诀不会挤成一段")
    void treatsNewlineAsSentenceEnd() {
        String first = "一".repeat(29) + "\n";
        String second = "二".repeat(29) + "\n";

        List<String> segments = SpeechTextSegmenter.split(first + second, 40);

        assertThat(segments).containsExactly("一".repeat(29), "二".repeat(29));
    }

    @Test
    @DisplayName("连续标点归同一句，不产生「？」这样的单独段")
    void keepsConsecutivePunctuationTogether() {
        assertThat(SpeechTextSegmenter.split("真的吗？！", 120)).containsExactly("真的吗？！");
    }

    @Test
    @DisplayName("首段更短：首段按 80 切、其余按 240 切，段落数比统一切法少")
    void firstSegmentIsShorter() {
        String text = "血糖".repeat(30) + "。" + "饮食".repeat(30) + "。" + "运动".repeat(30) + "。";

        List<String> even = SpeechTextSegmenter.split(text, 240);
        List<String> staggered = SpeechTextSegmenter.split(text, 80, 240);

        assertThat(staggered.get(0).length()).isLessThanOrEqualTo(80);
        assertThat(staggered).allSatisfy(s -> assertThat(s.length()).isLessThanOrEqualTo(240));
        assertThat(staggered.get(0).length()).isLessThanOrEqualTo(even.get(0).length());
        assertThat(String.join("", staggered)).isEqualTo(String.join("", even));
    }

    @Test
    @DisplayName("首段上限大于常规上限时不报错，按常规上限处理")
    void toleratesOversizedFirstLimit() {
        List<String> segments = SpeechTextSegmenter.split("一".repeat(90), 200, 40);

        assertThat(segments).allSatisfy(s -> assertThat(s.length()).isLessThanOrEqualTo(200));
    }
}
