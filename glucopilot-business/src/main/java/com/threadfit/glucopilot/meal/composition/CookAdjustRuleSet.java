package com.threadfit.glucopilot.meal.composition;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一版做法调整规则的不可变快照。
 *
 * <p>把“规则表里读到什么”与“怎么组装展示”分开：组装器只依赖这个值对象，
 * 读表失败时由 {@link CookAdjustRuleService} 回退 {@link #defaults()}，
 * 展示链路不会因为规则表缺失而失败。</p>
 */
public record CookAdjustRuleSet(String version, Map<String, Rule> byCookMethod) {

    /** 单条做法规则。 */
    public record Rule(
            String cookMethod,
            BigDecimal oilG,
            BigDecimal kcalPerG,
            boolean dilutedByWater,
            String note) {

        public boolean hasOil() {
            return oilG != null && oilG.signum() > 0;
        }

        public BigDecimal oilCaloriesKcal() {
            if (!hasOil()) {
                return BigDecimal.ZERO;
            }
            BigDecimal perGram = kcalPerG == null ? new BigDecimal("9.0") : kcalPerG;
            return oilG.multiply(perGram);
        }
    }

    public static final String DEFAULT_VERSION = "2026.12.1";

    private static final Rule NONE =
            new Rule(null, BigDecimal.ZERO, new BigDecimal("9.0"), false, null);

    /** 未知/空的烹饪方式：不加油、不提示含水。 */
    public Rule find(String cookMethod) {
        if (cookMethod == null) {
            return NONE;
        }
        Rule rule = byCookMethod == null ? null : byCookMethod.get(cookMethod.trim());
        return rule == null ? NONE : rule;
    }

    /** 规则表不可用时的内置兜底，与 V129 种子保持一致。 */
    public static CookAdjustRuleSet defaults() {
        Map<String, Rule> map = new LinkedHashMap<>();
        map.put("炒", oil("炒", "8.0"));
        map.put("煎", oil("煎", "6.0"));
        map.put("炸", oil("炸", "12.0"));
        map.put("烤", oil("烤", "3.0"));
        map.put("蒸", water("蒸", "蒸/煮类含水分，每 100g 实际浓度低于食材库数值。"));
        map.put("煮", water("煮", "蒸/煮类含水分，每 100g 实际浓度低于食材库数值。"));
        map.put("炖", water("炖", "炖煮类含汤汁，每 100g 实际浓度低于食材库数值。"));
        map.put("凉拌", none("凉拌"));
        map.put("生食", none("生食"));
        map.put("其他", none("其他"));
        return new CookAdjustRuleSet(DEFAULT_VERSION, Collections.unmodifiableMap(map));
    }

    private static Rule oil(String method, String oilG) {
        return new Rule(method, new BigDecimal(oilG), new BigDecimal("9.0"), false, null);
    }

    private static Rule water(String method, String note) {
        return new Rule(method, BigDecimal.ZERO, new BigDecimal("9.0"), true, note);
    }

    private static Rule none(String method) {
        return new Rule(method, BigDecimal.ZERO, new BigDecimal("9.0"), false, null);
    }
}
