package com.threadfit.glucopilot.ai.model.capability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 能力集合里 {@code embed} 这一档的语义。
 *
 * <p>重点不是「能解析出 embed」，而是<b>池归属</b>：{@code pool()} 必须先判 embed。
 * 若某个模型被误配成 {@code text,embed} 而 pool() 先判 text，它就会被当成文本默认模型，
 * 于是所有对话请求都发给一个只会返回向量的端点——这类错误在启动日志里看不出来，
 * 只会在第一次对话时以「模型返回格式不对」的形式出现。</p>
 */
class AiModelCapabilityTest {

    @Test
    @DisplayName("embed 是独立能力，且不冒充文本/视觉")
    void embedIsItsOwnCapability() {
        AiModelCapability capability = AiModelCapability.parse("embed");

        assertThat(capability.value()).isEqualTo("embed");
        assertThat(capability.embedding()).isTrue();
        assertThat(capability.vision()).isFalse();
        assertThat(capability.contains(AiModelCapability.TOOL)).isFalse();
        assertThat(capability.displayText()).contains("向量");
    }

    @Test
    @DisplayName("yaml 兜底的向量模型只带 embed 一个 token")
    void embedDefaultsIsEmbedOnly() {
        assertThat(AiModelCapability.embedDefaults().value()).isEqualTo("embed");
        assertThat(AiModelCapability.embedDefaults().embedding()).isTrue();
    }

    @Test
    @DisplayName("误配成 text,embed 也必须进向量池——pool() 先判 embed")
    void embedWinsPoolPrecedence() {
        assertThat(AiModelCapability.parse("text,embed").pool()).isEqualTo("embed");
        assertThat(AiModelCapability.parse("embed,vision").pool()).isEqualTo("embed");
        assertThat(AiModelCapability.parse("text,vision").pool()).isEqualTo("vision");
        assertThat(AiModelCapability.parse("text,tool,stream").pool()).isEqualTo("text");
    }

    @Test
    @DisplayName("非法能力标记的报错要把合法取值列全（含 embed）")
    void strictParseNamesEveryToken() {
        assertThatThrownBy(() -> AiModelCapability.parseStrict("image"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("text")
                .hasMessageContaining("vision")
                .hasMessageContaining("embed");
    }
}
