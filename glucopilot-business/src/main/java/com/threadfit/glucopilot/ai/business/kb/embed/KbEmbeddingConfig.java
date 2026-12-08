package com.threadfit.glucopilot.ai.business.kb.embed;

import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import com.threadfit.glucopilot.ai.model.runtime.AiModelSpec;
import com.threadfit.glucopilot.ai.model.service.AiRuntimeConfigService;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/**
 * 知识库向量化通道的装配。
 *
 * <p>模型参数来自 {@link AiRuntimeConfigService#embedSpec()}——也就是「后台能力含 embed 的默认行 →
 * {@code ai.channels.embed} 兜底」这条链，与文本/视觉两条通道同构，不在 yaml 里再钉死一份模型名
 * （否则后台改配置不生效，这类「改了不起作用」的问题最难排查）。</p>
 *
 * <p>构造失败<b>不阻断启动</b>：知识库是增量能力，向量通道没配好不应该让整个服务起不来；
 * 此时 {@link KbEmbeddingClient#available()} 为 false，索引任务写 {@code EMBED_AUTH} 失败态，
 * 运营在后台能看到原因。这比"启动直接崩、但运维不知道为什么"更可运维。</p>
 *
 * <p>注意这里<b>不</b>把 {@code EmbeddingModel} 注册成容器里的 Bean：Spring AI 的自动装配
 * 会按 {@code EmbeddingModel} 类型找 Bean，注册一个我们自己拼的实例容易跟自动装配互相干扰
 * （聊天侧 {@code DynamicChatModel} 就是靠自定义 {@code ChatModel} Bean 才绕开自动装配的）。
 * 只暴露一个语义明确的 {@link KbEmbeddingClient}。</p>
 */
@Configuration
@ConditionalOnProperty(prefix = "ai.kb", name = "enabled", havingValue = "true")
public class KbEmbeddingConfig {

    private static final Logger log = LoggerFactory.getLogger(KbEmbeddingConfig.class);

    private static final int MAX_RETRIES = 3;

    /**
     * 构造向量化客户端：读 {@code ai.channels.embed} 与 {@code ai.kb.embed}，
     * 拼出 {@link org.springframework.ai.openai.OpenAiEmbeddingModel}（baseUrl/apiKey/model/维度/超时）。
     *
     * @param runtimeConfig 运行时模型配置，用来解析「向量通道」的 baseUrl/apiKey/model
     * @param properties 知识库配置（{@code ai.kb.*}），提供维度与批量条数
     * @param observationRegistry 观测注册表，缺省用 NOOP
     * @return 可用时返回真实客户端；地址或密钥缺失、构造异常时返回 {@code available()=false} 的降级客户端
     */
    @Bean
    public KbEmbeddingClient kbEmbeddingClient(AiRuntimeConfigService runtimeConfig,
                                               com.threadfit.glucopilot.ai.model.mapper.AiModelConfigMapper modelConfigMapper,
                                               AiKbProperties properties,
                                               ObjectProvider<ObservationRegistry> observationRegistry) {
        AiModelSpec spec = runtimeConfig.embedSpec();
        // 维度首选模型自己声明的（ai_model_config.embedding_dim）：换模型时不必改 yaml；
        // ai.kb.embed.dim 只做兜底，同时代表 PG 里 vector(N) 的列宽。
        Integer declaredDim = modelConfigMapper.selectEmbeddingDim(spec.modelCode());
        int columnDim = properties.getEmbed().getDim();
        int dim = declaredDim == null ? columnDim : declaredDim;
        int textsPerRequest = properties.getEmbed().getTextsPerRequest();
        if (declaredDim != null && declaredDim != columnDim) {
            // 不一致不能"取其一"：写进 vector(1024) 会失败，截断到 1024 又会得到一个与模型语义不符的向量。
            log.error("向量维度冲突：模型 {} 声明 {} 维，但 PG 列宽是 {} 维；向量化不启动。"
                    + "请登记一个与列宽一致的模型，或先迁移 kb_chunk_vec 的列宽并全量重嵌",
                    spec.modelCode(), declaredDim, columnDim);
            return new SpringAiKbEmbeddingClient(null, spec.modelEndpoint(), columnDim, textsPerRequest);
        }
        log.info("向量维度取值：{} 维（来源：{}）", dim, declaredDim == null ? "ai.kb.embed.dim 兜底" : "模型配置 embedding_dim");

        if (!StringUtils.hasText(spec.baseUrl()) || !StringUtils.hasText(spec.apiKey())) {
            log.warn("知识库向量通道未配置（base-url 或 api-key 为空），向量化不可用；"
                    + "请在 application-local.yaml 或 AI_EMBED_BASE_URL/AI_EMBED_API_KEY 中补齐");
            return new SpringAiKbEmbeddingClient(null, spec.modelCode(), dim, textsPerRequest);
        }

        try {
            OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder()
                    .baseUrl(spec.baseUrl())
                    .apiKey(spec.apiKey())
                    .model(spec.modelEndpoint())
                    .dimensions(dim)
                    .timeout(Duration.ofMillis(spec.timeout().toMillis()))
                    .maxRetries(MAX_RETRIES)
                    .build();
            ObservationRegistry registry = observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP);
            OpenAiEmbeddingModel model = OpenAiEmbeddingModel.builder()
                    .options(options)
                    .observationRegistry(registry)
                    .build();
            log.info("知识库向量通道就绪：{}（模型 {}，维度 {}，每批 {} 条）",
                    spec.baseUrl(), spec.modelEndpoint(), dim, textsPerRequest);
            return new SpringAiKbEmbeddingClient(model, spec.modelEndpoint(), dim, textsPerRequest);
        } catch (RuntimeException e) {
            log.error("知识库向量通道构造失败，向量化不可用：{}", e.toString(), e);
            return new SpringAiKbEmbeddingClient(null, spec.modelEndpoint(), dim, textsPerRequest);
        }
    }
}
