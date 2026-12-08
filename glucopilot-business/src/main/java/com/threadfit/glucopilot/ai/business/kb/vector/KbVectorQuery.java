package com.threadfit.glucopilot.ai.business.kb.vector;

import java.util.List;

/**
 * 一次向量检索请求。
 *
 * @param embedding  问题向量（或查询改写后的向量），维度必须等于 {@code ai.kb.embed.dim}
 * @param embedModel 生成这批向量的模型标识；检索只在该模型的空间里做（不同模型的向量不可比）
 * @param categories 允许命中的类别；空/null 表示不限
 * @param limit      最多返回多少条
 */
public record KbVectorQuery(float[] embedding, String embedModel, List<String> categories, int limit) {

    public KbVectorQuery {
        if (embedding == null || embedding.length == 0) {
            throw new IllegalArgumentException("embedding 不能为空");
        }
        if (embedModel == null || embedModel.isBlank()) {
            throw new IllegalArgumentException("embedModel 不能为空");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit 必须为正数：" + limit);
        }
        categories = categories == null ? List.of() : List.copyOf(categories);
    }

    /**
     * 查询向量的维度。
     * @return 维度
     */
    public int dim() {
        return embedding.length;
    }

    /**
     * 是否按类目过滤。
     * @return 类目列表非空时为 true
     */
    public boolean filtersByCategory() {
        return !categories.isEmpty();
    }
}
