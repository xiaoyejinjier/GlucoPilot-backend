package com.threadfit.glucopilot.ai.model.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 向量化（embeddings）连通性探针：后台「测试」按钮与「保存前校验」在 {@code capability=embed} 时走这里。
 *
 * <p><b>为什么必须有这条分支</b>：聊天探针打的是 {@code /chat/completions}，而向量模型只提供
 * {@code /embeddings}。拿聊天探针对着 {@code text-embedding-v3} 发请求，厂商必然回 400/404，
 * 于是「配置正确」被报成「连通失败」，连保存都会被 {@code verifyBeforeSave} 拦住——与视觉探针
 * 早期用 1×1 PNG 被判 InvalidParameter 是同一类事故（探针本身触发了厂商的接口约束）。</p>
 *
 * <p><b>为什么单独一个类而不是塞进 {@link ChatModelFactory}</b>：这里不需要 Spring AI 的
 * {@code ChatModel}/{@code EmbeddingModel}——探测只需要一次原始 HTTP 往返，用
 * {@code java.net.http.HttpClient} 直接发能少一层抽象，也让失败原因保持成「HTTP 状态 + 厂商原文」，
 * 便于按状态码归类。</p>
 *
 * <p>探针只发 {@code ping} 一个词（1 条输入，最多几十 token），不会产生可观的调用费用。</p>
 */
final class EmbeddingProbe {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 共享一个 HttpClient：{@code HttpClient} 内部有连接池与选择器线程，按调用新建会泄漏线程。
     * 连接超时固定 10s，单请求超时由调用方传入（后台是 {@code ai.model.test-timeout}）。
     */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    /** 探针输入。一个词足够验证鉴权 + 模型名 + 返回结构。 */
    private static final String PROBE_TEXT = "ping";

    private EmbeddingProbe() {
    }

    /**
     * 发一次 embeddings 请求并归类结果。
     *
     * @param spec    模型规格（baseUrl/apiKey/modelEndpoint 来自后台配置或 yaml 通道）
     * @param timeout 单请求超时；为 null 时不设上限（交给 HttpClient 的连接超时兜底）
     * @return 与聊天探针同构的 {@link ChatModelFactory.ConnectivityResult}；任何异常都转成失败态而不外抛
     */
    static ChatModelFactory.ConnectivityResult probe(AiModelSpec spec, Duration timeout) {
        if (!StringUtils.hasText(spec.baseUrl())) {
            return ChatModelFactory.ConnectivityResult.fail("NETWORK", 0,
                    "base-url 为空：请填写 OpenAI 兼容地址，例如 https://dashscope.aliyuncs.com/compatible-mode/v1");
        }
        if (!StringUtils.hasText(spec.apiKey())) {
            return ChatModelFactory.ConnectivityResult.fail("AUTH", 0,
                    "api-key 为空：向量模型必须自带可用密钥");
        }
        long start = System.nanoTime();
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(embeddingUrl(spec.baseUrl())))
                    .header("Authorization", "Bearer " + spec.apiKey())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body(spec), StandardCharsets.UTF_8));
            if (timeout != null) {
                builder.timeout(timeout);
            }
            HttpResponse<String> response = HTTP.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long elapsedMs = elapsedMs(start);
            if (response.statusCode() / 100 == 2) {
                return ok(elapsedMs, response.body(), spec);
            }
            return ChatModelFactory.ConnectivityResult.fail(
                    classifyStatus(response.statusCode()), elapsedMs,
                    truncate("HTTP " + response.statusCode() + " " + response.body()));
        } catch (HttpTimeoutException e) {
            return ChatModelFactory.ConnectivityResult.fail("TIMEOUT", elapsedMs(start),
                    truncate("等待超过 " + timeout + "：" + e.getMessage()));
        } catch (InterruptedException e) {
            // 恢复中断标记再归类：线程池关闭时正在跑的探测不应把中断状态吞掉
            Thread.currentThread().interrupt();
            return ChatModelFactory.ConnectivityResult.fail("TIMEOUT", elapsedMs(start),
                    truncate("请求被中断：" + e.getMessage()));
        } catch (IOException e) {
            return ChatModelFactory.ConnectivityResult.fail("NETWORK", elapsedMs(start), truncate(e.getMessage()));
        } catch (RuntimeException e) {
            // URI 非法、body 序列化失败等本地错误：沿用聊天侧同一套启发式归类，管理员看到的分类口径保持一致
            return ChatModelFactory.ConnectivityResult.fail(ChatModelFactory.classify(e), elapsedMs(start),
                    truncate(e.getMessage()));
        }
    }

    /** 2xx 时解析 {@code data[0].embedding.length}，把「维度」当成最有信息量的回显。 */
    private static ChatModelFactory.ConnectivityResult ok(long elapsedMs, String responseBody, AiModelSpec spec) {
        int dim = 0;
        String modelEcho = spec.modelEndpoint();
        try {
            JsonNode root = MAPPER.readTree(responseBody);
            JsonNode data = root.path("data");
            if (data.isArray() && data.size() > 0) {
                dim = data.get(0).path("embedding").size();
            }
            if (StringUtils.hasText(root.path("model").asText())) {
                modelEcho = root.path("model").asText();
            }
        } catch (IOException e) {
            // 200 但 body 不是 JSON：说明 baseUrl 指到了别的服务（比如网关首页），仍然算不通
            return ChatModelFactory.ConnectivityResult.fail("BAD_REQUEST", elapsedMs,
                    truncate("返回 200 但 body 不是 JSON：" + responseBody));
        }
        if (dim <= 0) {
            return ChatModelFactory.ConnectivityResult.fail("BAD_REQUEST", elapsedMs,
                    truncate("返回 200 但没有 embedding 字段：" + responseBody));
        }
        return ChatModelFactory.ConnectivityResult.ok(elapsedMs, modelEcho,
                "返回 " + dim + " 维向量（探针输入 \"" + PROBE_TEXT + "\"）");
    }

    /** HTTP 状态 → 与聊天探针一致的分类口径。 */
    private static String classifyStatus(int status) {
        return switch (status) {
            case 401, 403 -> "AUTH";
            case 404 -> "MODEL_NOT_FOUND";
            case 400, 422 -> "BAD_REQUEST";
            case 429 -> "RATE_LIMIT";
            default -> "UNKNOWN";
        };
    }

    /** 请求体：模型名取 {@code model_endpoint}（OpenAI 兼容协议里的真实模型 id）。 */
    private static String body(AiModelSpec spec) throws IOException {
        String model = StringUtils.hasText(spec.modelEndpoint()) ? spec.modelEndpoint() : spec.modelCode();
        return MAPPER.writeValueAsString(Map.of("model", model, "input", List.of(PROBE_TEXT)));
    }

    /** 拼 {@code .../embeddings}；baseUrl 末尾可能带斜杠（管理员手填时很常见）。 */
    static String embeddingUrl(String baseUrl) {
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed + "/embeddings";
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static String truncate(String message) {
        if (message == null) {
            return "";
        }
        return message.length() <= 600 ? message : message.substring(0, 600);
    }
}
