package com.threadfit.glucopilot.ai.business.kb.retrieve.dto;

/**
 * 一次检索请求。
 *
 * @param query    用户的原始问句（不做改写，最小实现里直接拿去双路召回）
 * @param category 可选：只查某一类（MEDICAL / PRODUCT），null 表示不限
 * @param topK     返回条数上限
 */
public record KbRetrieveQuery(String query, String category, int topK, Audience audience) {

    /** 检索侧受众：决定哪些 audience 的文档能被查出来（见 KbDocVersionMapper#selectVisibleForAudience）。 */
    public enum Audience {
        /** 用户对话：只有 USER 与 BOTH。 */
        USER,
        /** 医生门户：DOCTOR 与 BOTH。 */
        DOCTOR
    }

    public KbRetrieveQuery {
        if (audience == null) {
            audience = Audience.USER;
        }
    }

    /**
     * 构造一个"用户侧"检索请求。
     * @param query 用户问题原文
     * @param category 类目过滤（MEDICAL/PRODUCT），空则不限
     * @param topK 最多返回几条片段
     * @return 检索请求（受众为 USER）
     * @param query 检索问句或 SQL 条件（按方法说明）
     * @param category 类目（MEDICAL / PRODUCT），空值表示不限
     * @param topK 返回条数（最终结果条数上限，内部会夹取到合法区间）
     */
    public static KbRetrieveQuery of(String query, String category, int topK) {
        return new KbRetrieveQuery(query, category, topK, Audience.USER);
    }

    /**
     * 构造一个"医生侧"检索请求：可见范围比用户侧大（含面向医生的文档）。
     * @param query 医生的问题原文
     * @param category 类目过滤
     * @param topK 最多返回几条
     * @return 检索请求（受众为 DOCTOR）
     * @param query 检索问句或 SQL 条件（按方法说明）
     * @param category 类目（MEDICAL / PRODUCT），空值表示不限
     * @param topK 返回条数（最终结果条数上限，内部会夹取到合法区间）
     */
    public static KbRetrieveQuery forDoctor(String query, String category, int topK) {
        return new KbRetrieveQuery(query, category, topK, Audience.DOCTOR);
    }

    /** 这一侧允许的 audience 集合——写死在这里，避免调用方随手传空集合把两侧都放开。 */
    public java.util.List<String> visibleAudiences() {
        return audience == Audience.DOCTOR
                ? java.util.List.of("DOCTOR", "BOTH")
                : java.util.List.of("USER", "BOTH");
    }

    /**
     * 是否按类目过滤。
     * @return 类目非空且不是"全部"时为 true
     */
    public boolean filtersByCategory() {
        return category != null && !category.isBlank();
    }
}
