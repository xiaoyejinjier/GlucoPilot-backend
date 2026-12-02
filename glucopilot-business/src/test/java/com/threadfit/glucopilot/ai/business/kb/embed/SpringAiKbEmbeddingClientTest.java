package com.threadfit.glucopilot.ai.business.kb.embed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.openai.errors.OpenAIIoException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * 向量化客户端的契约：<b>顺序、维度、失败分类</b>。
 *
 * <p>用 Mockito 桩 {@link EmbeddingModel} 而不是真调厂商：这里要验的是我们自己的
 * 分批逻辑与异常翻译，厂商侧的可用性由真机探针负责（两件事不该混在一个测试里——
 * 混在一起的结果是 CI 红了一时说不清是网络问题还是代码问题）。</p>
 */
class SpringAiKbEmbeddingClientTest {

    private static final int DIM = 3;

    @Test
    @DisplayName("单条文本应返回向量并保持维度")
    void embedsSingleText() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(model.embed("你好")).thenReturn(vector(0.1f));
        SpringAiKbEmbeddingClient client = new SpringAiKbEmbeddingClient(model, "m", DIM, 10);

        float[] result = client.embed("你好");

        assertThat(result).hasSize(DIM);
        assertThat(result[0]).isEqualTo(0.1f);
        assertThat(client.model()).isEqualTo("m");
        assertThat(client.dim()).isEqualTo(DIM);
        assertThat(client.available()).isTrue();
    }

    @Test
    @DisplayName("批量应按 texts-per-request 分批、且返回顺序与入参一致")
    void embedsInBatchesPreservingOrder() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        // 每批返回的向量第一个分量用"该文本长度"当指纹，便于断言顺序
        List<String> first = List.of("aa", "bbb");
        List<String> second = List.of("cccc", "ddddd");
        List<String> third = List.of("eeeeee");
        when(model.embed(first)).thenReturn(List.of(vector(2f), vector(3f)));
        when(model.embed(second)).thenReturn(List.of(vector(4f), vector(5f)));
        when(model.embed(third)).thenReturn(List.of(vector(6f)));
        SpringAiKbEmbeddingClient client = new SpringAiKbEmbeddingClient(model, "m", DIM, 2);

        List<String> texts = List.of("aa", "bbb", "cccc", "ddddd", "eeeeee");
        List<float[]> result = client.embedAll(texts);

        assertThat(result).hasSize(5);
        assertThat(result.get(0)[0]).isEqualTo(2f);
        assertThat(result.get(2)[0]).isEqualTo(4f);
        assertThat(result.get(4)[0]).isEqualTo(6f);
        verify(model).embed(first);
        verify(model).embed(second);
        verify(model).embed(third);
    }

    @Test
    @DisplayName("空列表不该打厂商接口")
    void emptyInputSkipsRemoteCall() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        SpringAiKbEmbeddingClient client = new SpringAiKbEmbeddingClient(model, "m", DIM, 10);

        assertThat(client.embedAll(List.of())).isEmpty();
        verifyNoInteractions(model);
    }

    @Test
    @DisplayName("维度不符应抛 DIMENSION（改模型必须重建全部向量）")
    void dimensionMismatchFailsFast() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        List<String> batch = new ArrayList<>(List.of("x"));
        when(model.embed(batch)).thenReturn(List.of(new float[] {1f, 2f}));
        SpringAiKbEmbeddingClient client = new SpringAiKbEmbeddingClient(model, "m", DIM, 10);

        assertThatThrownBy(() -> client.embedAll(batch))
                .isInstanceOf(KbEmbeddingException.class)
                .satisfies(e -> assertThat(((KbEmbeddingException) e).failure())
                        .isEqualTo(EmbeddingFailure.DIMENSION))
                .hasMessageContaining("期望 3");
    }

    @Test
    @DisplayName("厂商返回条数不对应抛 EMPTY_RESULT（不能把半批当整批）")
    void wrongBatchSizeFailsFast() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        List<String> batch = new ArrayList<>(List.of("x", "y"));
        when(model.embed(batch)).thenReturn(List.of(vector(1f)));
        SpringAiKbEmbeddingClient client = new SpringAiKbEmbeddingClient(model, "m", DIM, 10);

        assertThatThrownBy(() -> client.embedAll(batch))
                .isInstanceOf(KbEmbeddingException.class)
                .satisfies(e -> assertThat(((KbEmbeddingException) e).failure())
                        .isEqualTo(EmbeddingFailure.EMPTY_RESULT));
    }

    @Test
    @DisplayName("超时（在 cause 链里）应归类为 TIMEOUT 且可重试")
    void timeoutIsRetryable() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(model.embed("x")).thenThrow(new RuntimeException(new SocketTimeoutException("read timed out")));
        SpringAiKbEmbeddingClient client = new SpringAiKbEmbeddingClient(model, "m", DIM, 10);

        assertThatThrownBy(() -> client.embed("x"))
                .isInstanceOf(KbEmbeddingException.class)
                .satisfies(e -> {
                    KbEmbeddingException ex = (KbEmbeddingException) e;
                    assertThat(ex.failure()).isEqualTo(EmbeddingFailure.TIMEOUT);
                    assertThat(ex.errorCode()).isEqualTo("EMBED_TIMEOUT");
                    assertThat(ex.failure().retryable()).isTrue();
                });
    }

    @Test
    @DisplayName("网络异常应归类为 NETWORK")
    void ioFailureIsNetwork() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(model.embed("x")).thenThrow(new OpenAIIoException("connection reset"));
        SpringAiKbEmbeddingClient client = new SpringAiKbEmbeddingClient(model, "m", DIM, 10);

        assertThatThrownBy(() -> client.embed("x"))
                .isInstanceOf(KbEmbeddingException.class)
                .satisfies(e -> assertThat(((KbEmbeddingException) e).failure())
                        .isEqualTo(EmbeddingFailure.NETWORK));
    }

    @Test
    @DisplayName("认不出的异常落 UNKNOWN，并保留原始消息便于排查")
    void unknownFailureKeepsMessage() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(model.embed("x")).thenThrow(new IllegalStateException("something odd"));
        SpringAiKbEmbeddingClient client = new SpringAiKbEmbeddingClient(model, "m", DIM, 10);

        assertThatThrownBy(() -> client.embed("x"))
                .isInstanceOf(KbEmbeddingException.class)
                .hasMessageContaining("something odd")
                .satisfies(e -> assertThat(((KbEmbeddingException) e).failure())
                        .isEqualTo(EmbeddingFailure.UNKNOWN));
    }

    @Test
    @DisplayName("模型没构造出来时 available 为 false，调用给 AUTH 而不是返回空向量")
    void unavailableClientFailsClosed() {
        SpringAiKbEmbeddingClient client = new SpringAiKbEmbeddingClient(null, "m", DIM, 10);

        assertThat(client.available()).isFalse();
        assertThatThrownBy(() -> client.embed("x"))
                .isInstanceOf(KbEmbeddingException.class)
                .satisfies(e -> assertThat(((KbEmbeddingException) e).failure())
                        .isEqualTo(EmbeddingFailure.AUTH));
    }

    private static float[] vector(float head) {
        float[] vector = new float[DIM];
        vector[0] = head;
        return vector;
    }
}
