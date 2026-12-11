package com.threadfit.glucopilot.community.moderation.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 审核命中的「原文定位」纯函数契约。
 *
 * <p>为什么单独测它：{@code community_moderation_hit} 的 {@code start_offset}/{@code snippet_hash}
 * 在黑盒测试里长期是 NULL——不是没写库，而是模型从不回传原文句，应用层也无从定位。
 * v2 提示词让模型逐字抄回一句之后，定位质量直接决定复核人能不能点开「哪一句违规」，
 * 所以这里把「整句命中 / 前后带标点 / 模型少抄几个字 / 完全没抄」四种情况钉死。
 *
 * <p>偏移是 1 基、半开区间（start 是第一个字符的位置，end 是最后一个字符的位置 + 1），
 * 与 {@code substring(start - 1, end - 1)} 配套——调用方少减 1 就会截错字。
 */
class ModerationEvidenceLocateTest {

    private static final String BODY = "今天分享一个偏方。据说每天喝苦瓜水就能根治糖尿病，不用吃药。大家试试。";

    @Test
    @DisplayName("整句都在正文里：偏移应正好框住那一句")
    void locatesExactSentence() {
        var span = CommunityModerationQueue.locate(BODY, "据说每天喝苦瓜水就能根治糖尿病，不用吃药");

        assertThat(span).isNotNull();
        assertThat(BODY.substring(span.start() - 1, span.end() - 1))
                .isEqualTo("据说每天喝苦瓜水就能根治糖尿病，不用吃药");
    }

    @Test
    @DisplayName("模型抄回的标点与正文一致：原样框住（含句号）")
    void locatesSentenceWhenPunctuationMatches() {
        var span = CommunityModerationQueue.locate(BODY, "据说每天喝苦瓜水就能根治糖尿病，不用吃药。");

        assertThat(span).isNotNull();
        assertThat(BODY.substring(span.start() - 1, span.end() - 1))
                .as("正文里就是这句带句号的原文，原样框住即可，不要为了剥标点而丢掉一个字")
                .isEqualTo("据说每天喝苦瓜水就能根治糖尿病，不用吃药。");
    }

    @Test
    @DisplayName("模型换了句末标点：剥掉标点后再定位")
    void locatesSentenceWhenPunctuationDiffers() {
        var span = CommunityModerationQueue.locate(BODY, "据说每天喝苦瓜水就能根治糖尿病，不用吃药！");

        assertThat(span).isNotNull();
        assertThat(BODY.substring(span.start() - 1, span.end() - 1))
                .as("模型把句号写成叹号也要能定位：剥掉标点后回到核心句")
                .isEqualTo("据说每天喝苦瓜水就能根治糖尿病，不用吃药");
    }

    @Test
    @DisplayName("模型少抄了尾巴：退让到能匹配的最长前缀")
    void locatesLongestMatchingPrefix() {
        var span = CommunityModerationQueue.locate(BODY, "据说每天喝苦瓜水就能根治糖尿病，不用吃药啊");

        assertThat(span)
                .as("末尾多了一个模型臆造的字，仍应定位到最长可匹配前缀，而不是整条命中作废")
                .isNotNull();
        assertThat(BODY.substring(span.start() - 1, span.end() - 1).length())
                .isBetween(12, 25);
    }

    @Test
    @DisplayName("完全对不上：返回 null，由调用方退化成只存指纹")
    void returnsNullWhenNoOverlap() {
        assertThat(CommunityModerationQueue.locate(BODY, "这是一句正文里根本不存在的话")).isNull();
        assertThat(CommunityModerationQueue.locate(BODY, "  ")).isNull();
        assertThat(CommunityModerationQueue.locate(null, "苦瓜水")).isNull();
    }

    @Test
    @DisplayName("指纹是稳定 SHA-256：同文同值、异文异值")
    void fingerprintIsStableSha256() {
        String a = CommunityModerationQueue.sha256Hex("据说每天喝苦瓜水就能根治糖尿病");
        String b = CommunityModerationQueue.sha256Hex("据说每天喝苦瓜水就能根治糖尿病");
        String c = CommunityModerationQueue.sha256Hex("据说每天喝苦瓜水就能根治糖尿病。");

        assertThat(a).hasSize(64).isEqualTo(b).isNotEqualTo(c);
    }
}
