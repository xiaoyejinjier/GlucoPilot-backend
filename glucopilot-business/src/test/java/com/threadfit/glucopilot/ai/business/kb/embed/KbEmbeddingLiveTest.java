package com.threadfit.glucopilot.ai.business.kb.embed;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;

/**
 * 真机验证向量通道：厂商的 {@code /embeddings} 到底通不通、维度对不对、相似度有没有区分度。
 *
 * <p>默认跳过（CI 里没有密钥，也不该为一个外部依赖让流水线变红）。本地要跑时：
 * <pre>
 *   $env:KB_EMBED_LIVE="true"
 *   $env:AI_EMBED_BASE_URL="https://dashscope.aliyuncs.com/compatible-mode/v1"
 *   $env:AI_EMBED_API_KEY="sk-..."
 *   $env:AI_EMBED_MODEL="text-embedding-v3"
 * </pre>
 *
 * <p>为什么单测之外还要这一条：单测全是桩，能证明「我们自己的分批与分类逻辑对」，
 * 但证明不了「厂商接口的入参形状我们没写错」——{@code dimensions} 参数、
 * 批量上限、返回结构这些只有真调才知道。</p>
 */
@EnabledIfEnvironmentVariable(named = "KB_EMBED_LIVE", matches = "true")
class KbEmbeddingLiveTest {

    private static final int DIM = 1024;

    private static SpringAiKbEmbeddingClient client;

    @BeforeAll
    static void setUp() {
        String baseUrl = System.getenv("AI_EMBED_BASE_URL");
        String apiKey = System.getenv("AI_EMBED_API_KEY");
        String model = System.getenv().getOrDefault("AI_EMBED_MODEL", "text-embedding-v3");
        OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .model(model)
                .dimensions(DIM)
                .timeout(Duration.ofSeconds(30))
                .maxRetries(1)
                .build();
        client = new SpringAiKbEmbeddingClient(
                OpenAiEmbeddingModel.builder().options(options).build(), model, DIM, 10);
    }

    @Test
    @DisplayName("单条向量维度应与配置一致")
    void embedsRealText() {
        assertThat(client.available()).isTrue();

        float[] vector = client.embed("格列美脲的常见不良反应有哪些？");

        assertThat(vector).hasSize(DIM);
        assertThat(norm(vector)).isGreaterThan(0.0);
    }

    @Test
    @DisplayName("批量应一次拿回多条、且语义相近的两句相似度高于无关句")
    void batchKeepsOrderAndSimilarity() {
        List<float[]> vectors = client.embedAll(List.of(
                "餐后两小时血糖偏高应该怎么办",
                "吃完饭两小时血糖高怎么办",
                "小区门口新开了一家川菜馆"));

        assertThat(vectors).hasSize(3);
        double related = cosine(vectors.get(0), vectors.get(1));
        double unrelated = cosine(vectors.get(0), vectors.get(2));

        // 同义改写必须比无关句更近——这是「向量检索到底有没有用」的最小证据
        assertThat(related).isGreaterThan(unrelated);
        assertThat(related).isGreaterThan(0.8);
    }

    private static double norm(float[] vector) {
        double sum = 0;
        for (float value : vector) {
            sum += value * (double) value;
        }
        return Math.sqrt(sum);
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * (double) b[i];
            na += a[i] * (double) a[i];
            nb += b[i] * (double) b[i];
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
