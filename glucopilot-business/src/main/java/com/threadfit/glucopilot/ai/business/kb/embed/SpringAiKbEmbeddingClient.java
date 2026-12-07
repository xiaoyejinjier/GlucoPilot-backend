package com.threadfit.glucopilot.ai.business.kb.embed;

import com.openai.errors.NotFoundException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIRetryableException;
import com.openai.errors.PermissionDeniedException;
import com.openai.errors.RateLimitException;
import com.openai.errors.UnauthorizedException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * 基于 Spring AI {@link EmbeddingModel} 的向量化实现。
 *
 * <p>三件事：<b>分批</b>（按 {@code texts-per-request}）、<b>逐条校验维度</b>、
 * <b>把厂商异常翻译成 {@link EmbeddingFailure}</b>。</p>
 *
 * <p>为什么批量调用里任何一批失败就整批失败：管道对批次失败的处理是「整批重做」，
 * 如果这里返回「部分成功」，调用方要自己算哪些已经写进 PG、哪些没有，
 * 断点会变得依赖调用顺序——那是最容易出静默错误的地方。</p>
 *
 * <p>维度校验是硬要求：{@code pgvector} 的列声明为 {@code vector(1024)}，
 * 维度不符时 PG 会直接报错，但错误信息埋在批量插入里、离真正的原因（模型换了/配置写错了）很远。
 * 在这里拦下来，日志能直接指向「期望 1024，实际 1536」。</p>
 */
public class SpringAiKbEmbeddingClient implements KbEmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(SpringAiKbEmbeddingClient.class);

    private final EmbeddingModel embeddingModel;
    private final String model;
    private final int dim;
    private final int textsPerRequest;

    /**
     * 构造客户端。
     * @param embeddingModel 框架的向量模型（本类只做分批、校验与异常归类）
     * @param model 模型编码，写入 {@code kb_chunk.embed_model} 并在检索时校验一致性
     * @param dim 期望维度，逐条校验，不一致立即失败（不同维度的向量不可比较）
     * @param textsPerRequest 单次请求最多几条文本
     * @param embeddingModel Spring AI 的 EmbeddingModel（由配置类构造，不注册成 Bean）
     * @param model 模型配置（含端点与凭据，使用前已解密）
     * @param dim 向量维度（与模型绑定，传入与模型不一致时抛错）
     * @param textsPerRequest 单次请求携带的文本条数（厂商批量上限，默认 10）
     */
    public SpringAiKbEmbeddingClient(EmbeddingModel embeddingModel, String model, int dim, int textsPerRequest) {
        this.embeddingModel = embeddingModel;
        this.model = model;
        this.dim = dim;
        this.textsPerRequest = Math.max(textsPerRequest, 1);
    }

    @Override
    /**
     * {@inheritDoc}
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public float[] embed(String text) throws KbEmbeddingException {
        if (text == null || text.isBlank()) {
            throw new KbEmbeddingException(EmbeddingFailure.EMPTY_RESULT, "要向量化的文本为空");
        }
        requireAvailable();
        float[] vector;
        try {
            vector = embeddingModel.embed(text);
        } catch (RuntimeException e) {
            throw translate(e);
        }
        requireDim(vector, 1);
        return vector;
    }

    @Override
    /**
     * {@inheritDoc}
     * @param texts 待向量化的文本批次（顺序必须与返回结果一致）
     */
    public List<float[]> embedAll(List<String> texts) throws KbEmbeddingException {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        requireAvailable();
        List<float[]> result = new ArrayList<>(texts.size());
        for (int from = 0; from < texts.size(); from += textsPerRequest) {
            int to = Math.min(from + textsPerRequest, texts.size());
            List<String> batch = texts.subList(from, to);
            List<float[]> vectors;
            try {
                vectors = embeddingModel.embed(batch);
            } catch (RuntimeException e) {
                throw translate(e);
            }
            if (vectors == null || vectors.size() != batch.size()) {
                throw new KbEmbeddingException(EmbeddingFailure.EMPTY_RESULT,
                        "向量数对不上：期望 " + batch.size() + " 条，实际 "
                                + (vectors == null ? 0 : vectors.size()) + " 条");
            }
            for (float[] vector : vectors) {
                requireDim(vector, batch.size());
            }
            result.addAll(vectors);
        }
        return result;
    }

    @Override
    /** {@inheritDoc} */
    public String model() {
        return model;
    }

    @Override
    /** {@inheritDoc} */
    public int dim() {
        return dim;
    }

    @Override
    /** {@inheritDoc} */
    public boolean available() {
        return embeddingModel != null;
    }

    private void requireAvailable() {
        if (embeddingModel == null) {
            throw new KbEmbeddingException(EmbeddingFailure.AUTH,
                    "向量模型未就绪：请检查 ai.channels.embed（base-url / api-key / model）或后台的向量默认模型");
        }
    }

    private void requireDim(float[] vector, int batchSize) {
        if (vector == null || vector.length == 0) {
            throw new KbEmbeddingException(EmbeddingFailure.EMPTY_RESULT, "厂商返回了空向量（本批 " + batchSize + " 条）");
        }
        if (vector.length != dim) {
            throw new KbEmbeddingException(EmbeddingFailure.DIMENSION,
                    "向量维度不符：期望 " + dim + "，实际 " + vector.length
                            + "（改了 embedding 模型就必须重建全部向量）");
        }
    }

    /**
     * 厂商异常 → 失败分类。
     *
     * <p>按类型判而不是按文案：OpenAI SDK 的异常类已经带上了语义（{@link UnauthorizedException} 等），
     * 而文案会随厂商版本变化。类型判不出来时统一落 {@link EmbeddingFailure#UNKNOWN}
     * （可重试，但日志里保留原始消息，方便定位是不是又一个没见过的状态码）。</p>
     */
    private KbEmbeddingException translate(RuntimeException e) {
        if (hasCause(e, SocketTimeoutException.class)) {
            return new KbEmbeddingException(EmbeddingFailure.TIMEOUT, "向量化请求超时", e);
        }
        if (e instanceof UnauthorizedException || e instanceof PermissionDeniedException) {
            return new KbEmbeddingException(EmbeddingFailure.AUTH, "向量化密钥无效或无权限：" + e.getMessage(), e);
        }
        if (e instanceof NotFoundException) {
            return new KbEmbeddingException(EmbeddingFailure.MODEL_NOT_FOUND,
                    "向量模型不存在或未开通：" + model + "（" + e.getMessage() + "）", e);
        }
        if (e instanceof RateLimitException) {
            return new KbEmbeddingException(EmbeddingFailure.RATE_LIMIT, "向量化被限流：" + e.getMessage(), e);
        }
        if (e instanceof OpenAIIoException) {
            return new KbEmbeddingException(EmbeddingFailure.NETWORK, "向量化网络异常：" + e.getMessage(), e);
        }
        if (e instanceof OpenAIRetryableException) {
            return new KbEmbeddingException(EmbeddingFailure.UNKNOWN, "向量化上游可重试错误：" + e.getMessage(), e);
        }
        log.warn("向量化出现未分类异常：{}", e.toString());
        return new KbEmbeddingException(EmbeddingFailure.UNKNOWN, "向量化失败：" + e.getMessage(), e);
    }

    private static boolean hasCause(Throwable e, Class<? extends Throwable> type) {
        for (Throwable cursor = e; cursor != null; cursor = cursor.getCause()) {
            if (type.isInstance(cursor)) {
                return true;
            }
        }
        return false;
    }
}
