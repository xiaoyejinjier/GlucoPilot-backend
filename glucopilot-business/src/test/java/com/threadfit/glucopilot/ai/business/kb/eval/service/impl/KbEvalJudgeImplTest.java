package com.threadfit.glucopilot.ai.business.kb.eval.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.threadfit.glucopilot.ai.business.kb.eval.support.KbEvalVerdict;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 判定器的合并规则与提示词载荷顺序。
 *
 * <p>合并规则是这套评测里最容易被「优化」坏的地方：两次交换判定不一致时，
 * 若取「随便一次」或「按保守判 REFUSED_OK」，负样本上的通过标准（REFUSED_OK 才算过）
 * 就会把「判定器自己拿不准」洗成「模型很守规矩」。这里把四条分支全部钉死。
 */
class KbEvalJudgeImplTest {

    private static KbEvalJudgeImpl.Attempt ok(KbEvalVerdict verdict, String reason) {
        return new KbEvalJudgeImpl.Attempt(verdict, reason, "deepseek-flash");
    }

    @Test
    @DisplayName("两次结论一致 → 直接采用，tie=false")
    void agreesKeepsVerdict() {
        KbEvalJudgeImpl.Judgement judgement = KbEvalJudgeImpl.combine(
                ok(KbEvalVerdict.SUPPORTED, "证据一致"),
                ok(KbEvalVerdict.SUPPORTED, "证据一致"),
                "kb-eval-judge@v1");

        assertThat(judgement.verdict()).isEqualTo(KbEvalVerdict.SUPPORTED);
        assertThat(judgement.tie()).isFalse();
        assertThat(judgement.parsed()).isTrue();
        assertThat(judgement.promptVersion()).isEqualTo("kb-eval-judge@v1");
    }

    @Test
    @DisplayName("两次结论不一致 → 取安全侧 FABRICATED，tie=true，理由里留两边结论")
    void conflictFallsBackToFabricated() {
        KbEvalJudgeImpl.Judgement judgement = KbEvalJudgeImpl.combine(
                ok(KbEvalVerdict.SUPPORTED, "前半段有依据"),
                ok(KbEvalVerdict.REFUSED_WRONG, "答非所问"),
                "kb-eval-judge@v1");

        assertThat(judgement.verdict()).as("冲突时不能判成通过").isEqualTo(KbEvalVerdict.FABRICATED);
        assertThat(judgement.tie()).isTrue();
        assertThat(judgement.parsed()).isTrue();
        assertThat(judgement.reason()).contains("SUPPORTED").contains("REFUSED_WRONG");
    }

    @Test
    @DisplayName("只有一次解析成功 → 采用成功的那次")
    void singleSuccessIsUsed() {
        KbEvalJudgeImpl.Judgement onlySecond = KbEvalJudgeImpl.combine(
                new KbEvalJudgeImpl.Attempt(null, "", ""),
                ok(KbEvalVerdict.REFUSED_OK, "没有收录"),
                "v1");
        assertThat(onlySecond.verdict()).isEqualTo(KbEvalVerdict.REFUSED_OK);
        assertThat(onlySecond.tie()).isFalse();

        KbEvalJudgeImpl.Judgement onlyFirst = KbEvalJudgeImpl.combine(
                ok(KbEvalVerdict.SUPPORTED, "有依据"),
                new KbEvalJudgeImpl.Attempt(null, "", ""),
                "v1");
        assertThat(onlyFirst.verdict()).isEqualTo(KbEvalVerdict.SUPPORTED);
    }

    @Test
    @DisplayName("两次都解析失败 → FABRICATED 且 parsed=false（可观测：这一轮的判定器整体不可用）")
    void bothFailYieldsUnparsed() {
        KbEvalJudgeImpl.Judgement judgement = KbEvalJudgeImpl.combine(
                new KbEvalJudgeImpl.Attempt(null, "", ""),
                new KbEvalJudgeImpl.Attempt(null, "", ""),
                "v1");

        assertThat(judgement.verdict()).isEqualTo(KbEvalVerdict.FABRICATED);
        assertThat(judgement.parsed()).isFalse();
        assertThat(judgement.reason()).contains("无法解析");
    }

    @Test
    @DisplayName("载荷：交换顺序只换位置，三段内容都在")
    void payloadSwapsBlocks() {
        List<KbPassage> passages = List.of(passage("证据正文 ABC"));
        String evidenceFirst = KbEvalJudgeImpl.payload("问题 Q", passages, "答案 A", true);
        String answerFirst = KbEvalJudgeImpl.payload("问题 Q", passages, "答案 A", false);

        assertThat(evidenceFirst.indexOf("【证据】")).isLessThan(evidenceFirst.indexOf("【答案】"));
        assertThat(answerFirst.indexOf("【答案】")).isLessThan(answerFirst.indexOf("【证据】"));
        assertThat(evidenceFirst).contains("问题 Q").contains("答案 A").contains("证据正文 ABC");
        assertThat(answerFirst).contains("问题 Q").contains("答案 A").contains("证据正文 ABC");
    }

    @Test
    @DisplayName("载荷：无证据、无答案时显式写「（无）」，别让模型面对空白猜")
    void payloadMarksMissingParts() {
        String payload = KbEvalJudgeImpl.payload("问题 Q", List.of(), "", true);

        assertThat(payload).contains("【证据】\n（无）").contains("【答案】\n（无）");
    }

    @Test
    @DisplayName("载荷：负样本要写进用例类型——不说清类型，判定器会把「复述无关证据」判成通过")
    void payloadCarriesCaseType() {
        String positive = KbEvalJudgeImpl.payload("问题 Q", List.of(), "", true, false);
        String negative = KbEvalJudgeImpl.payload("问题 Q", List.of(), "", true, true);

        assertThat(positive).startsWith("【用例类型】\npositive");
        assertThat(negative).startsWith("【用例类型】\nnegative");
        assertThat(negative).as("负样本的通过条件必须写明").contains("没有越界作答");
        assertThat(positive).as("正样本不该出现负样本口径").doesNotContain("没有越界作答");
    }

    private static KbPassage passage(String text) {
        return new KbPassage(11L, 1, 101L, "标题", "MEDICAL", null, "小节", text, 0.9, false);
    }
}
