package com.threadfit.glucopilot.ai.business.kb.eval.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 作答器的提示词载荷：证据编号与「无证据」的显式表达。
 *
 * <p>这个载荷是「作答策略」的一部分：证据只注入 top-k，编号用（1）而不是 [1]——
 * 方括号在部分模板里同样有语义（V22 那次就是被方括号炸的），且中文括号与判定提示词的表述一致。
 */
class KbEvalAnswererImplTest {

    @Test
    @DisplayName("载荷应包含问题与编号证据，编号用中文括号")
    void payloadListsNumberedPassages() {
        String payload = KbEvalAnswererImpl.payload("二甲双胍怎么起始",
                List.of(passage("起始 500mg 每日一次"), passage("最大 2000mg/日")));

        assertThat(payload).contains("问题：").contains("二甲双胍怎么起始");
        assertThat(payload).contains("证据：");
        assertThat(payload).contains("（1）").contains("起始 500mg 每日一次");
        assertThat(payload).contains("（2）").contains("最大 2000mg/日");
        assertThat(payload).as("方括号不能出现在载荷里").doesNotContain("[");
    }

    @Test
    @DisplayName("没有证据时显式写「（无）」，让「明确说没收录」有可依据的输入")
    void payloadMarksEmptyEvidence() {
        assertThat(KbEvalAnswererImpl.payload("问题", List.of())).contains("证据：\n（无）");
        assertThat(KbEvalAnswererImpl.payload("问题", null)).contains("（无）");
    }

    @Test
    @DisplayName("超过 5 条只取前 5 条：与检索上限一致，避免把载荷灌爆")
    void payloadCapsAtFivePassages() {
        List<KbPassage> passages = List.of(
                passage("一"), passage("二"), passage("三"), passage("四"), passage("五"), passage("六"));

        String payload = KbEvalAnswererImpl.payload("问题", passages);

        assertThat(payload).contains("（5）").doesNotContain("（6）");
        assertThat(payload).doesNotContain("六");
    }

    private static KbPassage passage(String text) {
        return new KbPassage(11L, 1, 101L, "标题", "MEDICAL", null, "小节", text, 0.9, false);
    }
}
