package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbReranker;
import com.threadfit.glucopilot.ai.client.AiChatClientRegistry;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 重排器单测。
 *
 * <p>只测能决定成败的那部分：提示词里有什么、回复怎么解析、异常怎么回退。
 * 真实调模型的顺序效果由评测接口（{@code POST /admin/v1/ai/kb/eval/runs}）在真库上体现，
 * 单测里断言"模型会怎么排"等于把测试绑在模型版本上。</p>
 */
class LlmKbRerankerTest {

    private static final String QUERY = "二甲双胍常见不良反应";

    @Test
    @DisplayName("解析：逗号分隔的编号按序返回，并转成 0 基下标")
    void parsesCommaSeparated() {
        assertThat(LlmKbReranker.parseOrder("3,1,5", 5)).containsExactly(2, 0, 4);
    }

    @Test
    @DisplayName("解析：容忍中文顿号、空格、方括号与换行，并去重")
    void parsesMessyReply() {
        assertThat(LlmKbReranker.parseOrder("2、2 [4]  1\n", 4)).containsExactly(1, 3, 0);
    }

    @Test
    @DisplayName("解析：越界编号与空回复都丢弃")
    void dropsOutOfRange() {
        assertThat(LlmKbReranker.parseOrder("9,0,2", 3)).containsExactly(1);
        assertThat(LlmKbReranker.parseOrder("没有相关的", 3)).isEmpty();
        assertThat(LlmKbReranker.parseOrder(null, 3)).isEmpty();
        assertThat(LlmKbReranker.parseOrder("1", 0)).isEmpty();
    }

    @Test
    @DisplayName("应用顺序：模型没列到的候选按原顺序补在后面，保证不丢候选")
    void keepsUnmentionedCandidates() {
        List<KbPassage> candidates = List.of(passage(11L, "A"), passage(22L, "B"), passage(33L, "C"));

        List<KbPassage> reordered = LlmKbReranker.applyOrder(candidates, List.of(2));

        assertThat(reordered).extracting(KbPassage::chunkId).containsExactly(33L, 11L, 22L);
    }

    @Test
    @DisplayName("提示词：带问题、编号、标题与小节，正文截断到 160 字")
    void promptCarriesNumberedSnippets() {
        String prompt = LlmKbReranker.prompt(QUERY, List.of(
                passage(1L, "甲".repeat(400)),
                passage(2L, "乙")));

        assertThat(prompt).contains("问题：" + QUERY);
        assertThat(prompt).contains("[1] 《二甲双胍用药说明》 小节：常见不良反应");
        assertThat(prompt).contains("[2] ");
        assertThat(prompt).contains("…");
        // 截断后不应出现第 200 个"甲"
        assertThat(prompt).doesNotContain("甲".repeat(200));
    }

    @Test
    @DisplayName("开关关闭时 available=false，并原样返回候选（不调模型）")
    void disabledPassesThrough() {
        AiKbProperties properties = new AiKbProperties();
        properties.getRetrieve().getRerank().setEnabled(false);
        LlmKbReranker reranker = new LlmKbReranker(mock(AiChatClientRegistry.class), properties);
        List<KbPassage> candidates = List.of(passage(1L, "甲"), passage(2L, "乙"));

        assertThat(reranker.available()).isFalse();
        assertThat(reranker.rerank(QUERY, candidates)).isSameAs(candidates);
    }

    @Test
    @DisplayName("底模不可用时 available=false")
    void unavailableWhenNoUtilityModel() {
        AiChatClientRegistry registry = mock(AiChatClientRegistry.class);
        when(registry.utilityAvailable()).thenReturn(false);
        LlmKbReranker reranker = new LlmKbReranker(registry, enabled());

        assertThat(reranker.available()).isFalse();
    }

    @Test
    @DisplayName("模型调用抛异常时原样返回，且不把异常抛给检索链路")
    void fallsBackOnModelFailure() {
        AiChatClientRegistry registry = mock(AiChatClientRegistry.class);
        when(registry.utilityAvailable()).thenReturn(true);
        when(registry.utilityClient()).thenThrow(new IllegalStateException("模型不可用"));
        LlmKbReranker reranker = new LlmKbReranker(registry, enabled());
        List<KbPassage> candidates = List.of(passage(1L, "甲"), passage(2L, "乙"));

        assertThat(reranker.rerank(QUERY, candidates)).isSameAs(candidates);
    }

    @Test
    @DisplayName("候选不足两条时不调模型（重排没有意义）")
    void skipsSingleCandidate() {
        AiChatClientRegistry registry = mock(AiChatClientRegistry.class);
        when(registry.utilityAvailable()).thenReturn(true);
        LlmKbReranker reranker = new LlmKbReranker(registry, enabled());
        List<KbPassage> single = List.of(passage(1L, "甲"));

        assertThat(reranker.rerank(QUERY, single)).isSameAs(single);
        assertThat(KbReranker.none().available()).isFalse();
    }

    private static AiKbProperties enabled() {
        AiKbProperties properties = new AiKbProperties();
        properties.getRetrieve().getRerank().setEnabled(true);
        return properties;
    }

    private static KbPassage passage(long chunkId, String text) {
        return new KbPassage(7L, 1, chunkId, "二甲双胍用药说明", "MEDICAL", null,
                "常见不良反应", text, 0.5, false);
    }
}
