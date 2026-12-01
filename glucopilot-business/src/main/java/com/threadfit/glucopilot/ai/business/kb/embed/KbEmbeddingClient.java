package com.threadfit.glucopilot.ai.business.kb.embed;

import java.util.List;

/**
 * 文本向量化出口（知识库专用）。
 *
 * <p>只有一个职责：把一段或一批文本变成固定维度的浮点数组。<b>不负责</b>入库、不负责缓存、
 * 不负责重试编排——重试是管道的决定（见 {@link EmbeddingFailure#retryable()}），
 * 这一层只把「为什么失败」翻译成枚举。</p>
 *
 * <p>为什么批量是 {@link #embedAll(List)} 而不是让调用方循环 {@link #embed(String)}：
 * 向量化按次计费且每次都付完整 RTT，一批 10 条与 10 次单条的耗时差一个数量级；
 * 但批量接口必须保证<b>返回顺序与入参一致、条数相同</b>，否则调用方拼错位置会把向量挂到别的 chunk 上。</p>
 */
public interface KbEmbeddingClient {

    /** 单段向量化。 */
    float[] embed(String text) throws KbEmbeddingException;

    /**
     * 批量向量化，返回顺序与 {@code texts} 一致。
     *
     * <p>空列表直接返回空列表（不打厂商接口）。实现方按配置的 texts-per-request 自行分批，
     * 对调用方表现为「一次调用、一次成功或一次失败」——部分批次成功也整体失败，
     * 因为管道对失败批次的处理是整批重做，混入部分成功的状态只会让断点更难判断。</p>
     */
    List<float[]> embedAll(List<String> texts) throws KbEmbeddingException;

    /** 当前使用的模型名（写进 {@code kb_chunk.embed_model}，也是向量可比性的边界）。 */
    String model();

    /** 期望维度（与 {@code kb_chunk_vec.embedding vector(1024)} 一致）。 */
    int dim();

    /**
     * 是否可用：配置齐全、模型对象构造成功。
     *
     * <p>不可用时 {@link #embed} 仍要抛出带明确分类的异常，而不是静默返回空向量——
     * 空向量会被当成合法数据写进 PG，之后所有相似度都是 0，排查成本极高。</p>
     */
    boolean available();
}
