package com.threadfit.glucopilot.ai.business.kb.retrieve.dto;

/**
 * 一次检索请求。
 *
 * @param query    用户的原始问句（不做改写，最小实现里直接拿去双路召回）
 * @param category 可选：只查某一类（MEDICAL / PRODUCT），null 表示不限
 * @param topK     返回条数上限
 */
public record KbRetrieveQuery(String query, String category, int topK) {

    public static KbRetrieveQuery of(String query, String category, int topK) {
        return new KbRetrieveQuery(query, category, topK);
    }

    public boolean filtersByCategory() {
        return category != null && !category.isBlank();
    }
}
