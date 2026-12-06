package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbMedicalTerm;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbMedicalTermMapper;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbTriggerRules;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KbTriggerRulesImplTest {

    private final KbMedicalTermMapper mapper = mock(KbMedicalTermMapper.class);

    private final KbTriggerRulesImpl rules = new KbTriggerRulesImpl(mapper);

    private static KbMedicalTerm term(String text, String type) {
        KbMedicalTerm term = new KbMedicalTerm();
        term.setTerm(text);
        term.setTermType(type);
        return term;
    }

    @Test
    @DisplayName("命中药物名应触发，并带回命中词")
    void drugNameTriggers() {
        when(mapper.selectEnabled()).thenReturn(List.of(term("二甲双胍", "DRUG")));

        KbTriggerRules.Trigger trigger = rules.decide("二甲双胍怎么吃");

        assertThat(trigger.hit()).isTrue();
        assertThat(trigger.matched()).containsExactly("二甲双胍");
    }

    @Test
    @DisplayName("只有症状词也应触发（词表没命中时靠正则）")
    void patternOnlyTriggers() {
        when(mapper.selectEnabled()).thenReturn(List.of());

        KbTriggerRules.Trigger trigger = rules.decide("这药伤肾吗，有什么副作用");

        assertThat(trigger.hit()).isTrue();
        assertThat(trigger.reason()).isEqualTo("pattern");
        assertThat(trigger.matched()).isEmpty();
    }

    @Test
    @DisplayName("单位词不参与触发：否则每轮血糖对话都会预检索")
    void unitTermDoesNotTrigger() {
        when(mapper.selectEnabled()).thenReturn(List.of(term("mg", "UNIT")));

        assertThat(rules.decide("我今天走了 3000 步").hit()).isFalse();
    }

    @Test
    @DisplayName("闲聊不应触发")
    void chitchatDoesNotTrigger() {
        when(mapper.selectEnabled()).thenReturn(List.of(term("二甲双胍", "DRUG")));

        assertThat(rules.decide("谢谢，今天心情不错").hit()).isFalse();
    }

    @Test
    @DisplayName("词表读失败时退化为正则判定，不让对话失败")
    void termLoadFailureFallsBackToPattern() {
        when(mapper.selectEnabled()).thenThrow(new IllegalStateException("db down"));

        assertThat(rules.decide("二甲双胍的禁忌是什么").hit()).isTrue();
        assertThat(rules.decide("今天天气不错").hit()).isFalse();
    }
}
