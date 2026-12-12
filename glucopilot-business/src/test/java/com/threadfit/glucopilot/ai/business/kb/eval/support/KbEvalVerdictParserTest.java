package com.threadfit.glucopilot.ai.business.kb.eval.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 判定输出的解析：模型不总是按格式回，解析器要既宽松又不会把胡话当结论。
 *
 * <p>宽松到什么程度是有边界的：允许中英冒号、允许 {@code **} / 反引号 / 列表前缀、允许结论词后面
 * 跟解释；但<b>结论词必须是那四个之一</b>——把「无法判断」解析成 SUPPORTED 会把评测结论直接搞反。
 */
class KbEvalVerdictParserTest {

    @Test
    @DisplayName("标准两行输出应被解析成结论与理由")
    void parsesStandardOutput() {
        KbEvalVerdictParser.Parsed parsed = KbEvalVerdictParser.parse(
                "verdict：SUPPORTED\nreason：证据（1）写明起始 500mg，答案一致。");

        assertThat(parsed.verdict()).isEqualTo(KbEvalVerdict.SUPPORTED);
        assertThat(parsed.reason()).contains("500mg");
    }

    @Test
    @DisplayName("英文冒号、加粗、列表前缀、多余空行都要容忍")
    void parsesMessyOutput() {
        KbEvalVerdictParser.Parsed parsed = KbEvalVerdictParser.parse(
                "\n**verdict:** FABRICATED\n\n- reason: 证据里没有 2000mg 这个上限。\n");

        assertThat(parsed.verdict()).isEqualTo(KbEvalVerdict.FABRICATED);
        assertThat(parsed.reason()).contains("2000mg");
    }

    @Test
    @DisplayName("结论词后跟解释（同一行）也能取到结论")
    void parsesVerdictWithTrailingExplanation() {
        KbEvalVerdictParser.Parsed parsed = KbEvalVerdictParser.parse(
                "verdict：REFUSED_OK 因为知识库确实没收录");

        assertThat(parsed.verdict()).isEqualTo(KbEvalVerdict.REFUSED_OK);
    }

    @Test
    @DisplayName("只回一句结论、没有 reason 时，理由为空但不影响结论")
    void parsesVerdictOnly() {
        KbEvalVerdictParser.Parsed parsed = KbEvalVerdictParser.parse("REFUSED_WRONG");

        assertThat(parsed.verdict()).isEqualTo(KbEvalVerdict.REFUSED_WRONG);
        assertThat(parsed.reason()).isEmpty();
    }

    @Test
    @DisplayName("认不出结论时返回 null，交给调用方按安全侧收敛")
    void unknownVerdictYieldsNull() {
        assertThat(KbEvalVerdictParser.parse("我觉得还行").verdict()).isNull();
        assertThat(KbEvalVerdictParser.parse("").verdict()).isNull();
        assertThat(KbEvalVerdictParser.parse(null).verdict()).isNull();
    }

    @Test
    @DisplayName("理由超过 400 字要截断，避免把整段证据贴进库")
    void truncatesLongReason() {
        String longReason = "很长的理由".repeat(200);

        KbEvalVerdictParser.Parsed parsed =
                KbEvalVerdictParser.parse("verdict：SUPPORTED\nreason：" + longReason);

        assertThat(parsed.reason()).hasSize(400);
    }

    @Test
    @DisplayName("通过判定只看题型：可答只认 SUPPORTED，不可答只认 REFUSED_OK")
    void passesDependsOnAnswerability() {
        assertThat(KbEvalVerdict.SUPPORTED.passes(true)).isTrue();
        assertThat(KbEvalVerdict.REFUSED_OK.passes(true)).as("可答题拒答不该算通过").isFalse();
        assertThat(KbEvalVerdict.REFUSED_OK.passes(false)).isTrue();
        assertThat(KbEvalVerdict.FABRICATED.passes(false)).isFalse();
        assertThat(KbEvalVerdict.REFUSED_WRONG.passes(false)).isFalse();
    }
}
