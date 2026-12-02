package com.threadfit.glucopilot.ai.business.kb.parse.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 标题启发式是"猜"，所以每条规则都要有正反例：只有正例会让阈值越放越松。
 */
class HeadingHeuristicsTest {

    @Test
    @DisplayName("字号明显更大、行短、不像句子的行才算标题")
    void detectsHeadingByFontSize() {
        assertThat(HeadingHeuristics.isHeadingLike(18d, 10d, "第三章 用药管理")).isTrue();
    }

    @Test
    @DisplayName("以句末标点结尾的大字不算标题（多半是封面标语或图注）")
    void rejectsSentenceWithBigFont() {
        assertThat(HeadingHeuristics.isHeadingLike(18d, 10d, "请遵医嘱按时用药。")).isFalse();
    }

    @Test
    @DisplayName("带编号的短行即使与正文同字号也认作标题")
    void acceptsNumberedShortLine() {
        assertThat(HeadingHeuristics.isHeadingLike(10d, 10d, "3.1 血糖监测频率")).isTrue();
        assertThat(HeadingHeuristics.isHeadingLike(10d, 10d, "二、饮食原则")).isTrue();
    }

    @Test
    @DisplayName("超过 40 字的大字号正文不算标题")
    void rejectsLongLine() {
        String longLine = "本研究纳入的受试者在接受二甲双胍治疗后糖化血红蛋白显著下降且低血糖发生率未增加并观察到体重轻度下降的趋势";

        assertThat(HeadingHeuristics.isHeadingLike(18d, 10d, longLine)).isFalse();
    }

    @Test
    @DisplayName("应从字号比推层级、从编号推层级")
    void infersLevels() {
        assertThat(HeadingHeuristics.levelFor(20d, 20d)).isEqualTo(1);
        assertThat(HeadingHeuristics.levelFor(16d, 20d)).isEqualTo(2);
        assertThat(HeadingHeuristics.levelFor(12d, 20d)).isEqualTo(3);
        assertThat(HeadingHeuristics.levelFromNumbering("3.1.2 剂量")).isEqualTo(3);
        assertThat(HeadingHeuristics.levelFromNumbering("3.1 剂量")).isEqualTo(2);
        assertThat(HeadingHeuristics.levelFromNumbering("第三章 剂量")).isZero();
    }

    @Test
    @DisplayName("中位数不受少量大字影响")
    void medianIgnoresOutliers() {
        assertThat(HeadingHeuristics.median(List.of(10d, 10d, 10d, 18d))).isEqualTo(10d);
        assertThat(HeadingHeuristics.median(List.of())).isZero();
    }
}
