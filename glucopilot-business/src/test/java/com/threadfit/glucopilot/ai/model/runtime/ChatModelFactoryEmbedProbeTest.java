package com.threadfit.glucopilot.ai.model.runtime;

import com.sun.net.httpserver.HttpServer;
import com.threadfit.glucopilot.ai.model.capability.AiModelCapability;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 向量模型的连通性探针：必须打 {@code /embeddings}，而不是聊天探针的 {@code /chat/completions}。
 *
 * <p>这条用例守住的是一个真实缺陷：向量行（{@code capability=embed}）被聊天探针测，厂商回
 * 400/404，管理员看到「连通失败」，保存也被 {@code verifyBeforeSave} 拦住——配置明明是对的。
 * 用本地 {@link HttpServer} 起一个假厂商，既验证「请求路径/请求体」也验证四种状态码的归类，
 * 不需要真实密钥，也不会花钱。</p>
 */
class ChatModelFactoryEmbedProbeTest {

    private HttpServer server;

    private final List<String> requestPaths = new ArrayList<>();

    private final List<String> requestBodies = new ArrayList<>();

    /** 假厂商返回的 HTTP 状态码与响应体，由每条用例设置。 */
    private final AtomicInteger status = new AtomicInteger(200);

    private volatile String responseBody = "{}";

    private volatile String contentType = "application/json";

    private String baseUrl;

    @BeforeEach
    void startFakeVendor() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestPaths.add(exchange.getRequestURI().getPath());
            requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(status.get(), payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/compatible-mode/v1";
    }

    @AfterEach
    void stopFakeVendor() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("embed 行走 /embeddings：返回维度作为回显，且不会请求 /chat/completions")
    void routesEmbedSpecToEmbeddingsEndpoint() {
        responseBody = "{\"model\":\"text-embedding-v3\",\"data\":[{\"embedding\":[0.1,0.2,0.3]}]}";

        ChatModelFactory.ConnectivityResult result = factory().test(spec(baseUrl, "sk-test"), Duration.ofSeconds(5));

        assertThat(result.ok()).isTrue();
        assertThat(result.category()).isEqualTo("OK");
        assertThat(result.modelEcho()).isEqualTo("text-embedding-v3");
        assertThat(result.message()).contains("3 维向量");
        assertThat(requestPaths).containsExactly("/compatible-mode/v1/embeddings");
        assertThat(requestBodies.get(0)).contains("\"model\":\"text-embedding-v3\"").contains("\"input\"");
    }

    @Test
    @DisplayName("401 归到 AUTH：管理员下一步该改密钥")
    void unauthorizedIsAuth() {
        status.set(401);
        responseBody = "{\"error\":{\"message\":\"Invalid API-key provided.\"}}";

        ChatModelFactory.ConnectivityResult result = factory().test(spec(baseUrl, "sk-bad"), Duration.ofSeconds(5));

        assertThat(result.ok()).isFalse();
        assertThat(result.category()).isEqualTo("AUTH");
        assertThat(result.advice()).contains("凭据无效");
        assertThat(result.message()).contains("401");
    }

    @Test
    @DisplayName("404 归到 MODEL_NOT_FOUND：管理员下一步该改模型名")
    void missingModelIsModelNotFound() {
        status.set(404);
        responseBody = "{\"error\":{\"message\":\"Model not exist.\"}}";

        ChatModelFactory.ConnectivityResult result = factory().test(spec(baseUrl, "sk-test"), Duration.ofSeconds(5));

        assertThat(result.category()).isEqualTo("MODEL_NOT_FOUND");
        assertThat(result.advice()).contains("模型名不存在");
    }

    @Test
    @DisplayName("200 但不是 embedding 结构（baseUrl 指到了别的服务）判 BAD_REQUEST，而不是假成功")
    void nonEmbeddingPayloadIsBadRequest() {
        responseBody = "<html>welcome</html>";
        contentType = "text/html";

        ChatModelFactory.ConnectivityResult result = factory().test(spec(baseUrl, "sk-test"), Duration.ofSeconds(5));

        assertThat(result.ok()).isFalse();
        assertThat(result.category()).isEqualTo("BAD_REQUEST");
    }

    @Test
    @DisplayName("200 且 data 为空数组同样判 BAD_REQUEST：没有向量就是没跑通")
    void emptyDataIsBadRequest() {
        responseBody = "{\"data\":[]}";

        ChatModelFactory.ConnectivityResult result = factory().test(spec(baseUrl, "sk-test"), Duration.ofSeconds(5));

        assertThat(result.ok()).isFalse();
        assertThat(result.category()).isEqualTo("BAD_REQUEST");
        assertThat(result.message()).contains("没有 embedding 字段");
    }

    @Test
    @DisplayName("缺 base-url 判 NETWORK、缺密钥判 AUTH，都不发请求")
    void missingConfigurationFailsFast() {
        ChatModelFactory.ConnectivityResult noBaseUrl = factory().test(spec("", "sk-test"), Duration.ofSeconds(5));
        ChatModelFactory.ConnectivityResult noKey = factory().test(spec("http://127.0.0.1:1/v1", ""),
                Duration.ofSeconds(5));

        assertThat(noBaseUrl.category()).isEqualTo("NETWORK");
        assertThat(noBaseUrl.message()).contains("base-url 为空");
        assertThat(noKey.category()).isEqualTo("AUTH");
        assertThat(noKey.message()).contains("api-key 为空");
        assertThat(requestPaths).isEmpty();
    }

    @Test
    @DisplayName("baseUrl 末尾带斜杠也不拼出 //embeddings")
    void embeddingUrlToleratesTrailingSlash() {
        assertThat(EmbeddingProbe.embeddingUrl("https://dashscope.aliyuncs.com/compatible-mode/v1/"))
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
    }

    /** 探针路径不会用到这两个 ObjectProvider（只有 build() 用），传 null 即可。 */
    private static ChatModelFactory factory() {
        return new ChatModelFactory(null, null);
    }

    private static AiModelSpec spec(String baseUrl, String apiKey) {
        return new AiModelSpec("text-embedding-v3", "百炼向量 v3", 2, baseUrl, apiKey,
                "text-embedding-v3", null, null, null, null, Duration.ofSeconds(30), "DB",
                AiModelCapability.embedDefaults());
    }
}
