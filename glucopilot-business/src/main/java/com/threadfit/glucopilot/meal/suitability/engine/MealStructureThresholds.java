package com.threadfit.glucopilot.meal.suitability.engine;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 整餐结构判定阈值（全部来自 {@code meal_suitability_config}，代码只提供缺行时的兜底值）。
 *
 * <p>为什么阈值落表而不是写死：主食克重、碳水占比、蔬菜门槛都是业务口径，产品随时可能调；
 * 「改了表却不生效」比「默认值写死在代码里」更难排查。
 *
 * <p>血糖阈值按 {@code diabetesType} 分键（妊娠/1 型可与 2 型不同）。当前各分型默认值相同，
 * 且 {@code glucose_threshold_pending_review=1}：<b>最终口径须由内分泌医生逐型确认</b>，
 * 医生给值后只改配置行、改这个开关，不动代码。
 */
public record MealStructureThresholds(
        Set<Integer> stapleCategories,
        Set<Integer> vegCategories,
        Set<Integer> proteinCategories,
        BigDecimal stapleWeightMaxG,
        BigDecimal stapleCarbRatioMax,
        BigDecimal vegRequiredCarbMinG,
        int lowConfidenceThreshold,
        Map<Integer, BigDecimal> glucoseWarnByType,
        Map<Integer, BigDecimal> glucoseHighByType,
        boolean glucoseThresholdPendingReview) {

    /** 配置键：主食大类（默认 1=主食） */
    public static final String KEY_STAPLE_CATEGORIES = "structure_staple_category_codes";
    /** 配置键：蔬菜大类（默认 3=蔬菜） */
    public static final String KEY_VEG_CATEGORIES = "structure_veg_category_codes";
    /** 配置键：蛋白质大类（默认 2 肉蛋 / 5 奶 / 6 豆制品） */
    public static final String KEY_PROTEIN_CATEGORIES = "structure_protein_category_codes";
    /** 配置键：主食过量判定——主食合计克重上限（含边界，超过即过量） */
    public static final String KEY_STAPLE_WEIGHT_MAX_G = "structure_staple_weight_max_g";
    /** 配置键：主食过量判定——主食碳水占整餐碳水比例上限（含边界，达到即过量） */
    public static final String KEY_STAPLE_CARB_RATIO_MAX = "structure_staple_carb_ratio_max";
    /** 配置键：无蔬菜提示的整餐碳水门槛（碳水太低的一餐不提示缺蔬菜） */
    public static final String KEY_VEG_REQUIRED_CARB_MIN_G = "structure_veg_required_carb_min_g";
    /** 配置键：低置信门槛（与识别链路的 low-confidence-threshold 同义，独立成键避免互相牵连） */
    public static final String KEY_LOW_CONFIDENCE = "structure_low_confidence_threshold";
    /** 配置键前缀：餐前血糖「偏高」阈值，按 diabetesType 分键（后缀 _0.._4） */
    public static final String KEY_GLUCOSE_WARN_PREFIX = "glucose_premeal_warn_diabetes_";
    /** 配置键前缀：餐前血糖「过高」阈值，按 diabetesType 分键（后缀 _0.._4） */
    public static final String KEY_GLUCOSE_HIGH_PREFIX = "glucose_premeal_high_diabetes_";
    /** 配置键：血糖阈值是否待医生确认（1=待确认，响应里透出给端上提示用） */
    public static final String KEY_GLUCOSE_PENDING_REVIEW = "glucose_threshold_pending_review";

    /** 默认值（与 V130 迁移的种子行保持一致）。 */
    public static final BigDecimal DEFAULT_STAPLE_WEIGHT_MAX_G = new BigDecimal("200");
    public static final BigDecimal DEFAULT_STAPLE_CARB_RATIO_MAX = new BigDecimal("0.65");
    public static final BigDecimal DEFAULT_VEG_REQUIRED_CARB_MIN_G = new BigDecimal("30");
    public static final BigDecimal DEFAULT_GLUCOSE_WARN = new BigDecimal("7.0");
    public static final BigDecimal DEFAULT_GLUCOSE_HIGH = new BigDecimal("10.0");
    public static final int DEFAULT_LOW_CONFIDENCE = 70;

    /** 糖尿病类型取值域：0未填/1一型/2二型/3妊娠/4其他（与 user_health 一致）。 */
    private static final Set<Integer> DIABETES_TYPES = Set.of(0, 1, 2, 3, 4);

    /** 缺行兜底：口径与 V130 种子一致（含按类型相同的默认血糖阈值）。 */
    public static MealStructureThresholds defaults() {
        return of(Map.of());
    }

    /** 从配置键值对构建；缺失或非法值一律回退默认值，不抛错（配置错不该让预览整体失败）。 */
    public static MealStructureThresholds of(Map<String, String> config) {
        Map<String, String> source = config == null ? Map.of() : config;

        Map<Integer, BigDecimal> warnByType = new java.util.HashMap<>();
        Map<Integer, BigDecimal> highByType = new java.util.HashMap<>();
        for (Integer type : DIABETES_TYPES) {
            warnByType.put(type, decimal(source.get(KEY_GLUCOSE_WARN_PREFIX + type), DEFAULT_GLUCOSE_WARN));
            highByType.put(type, decimal(source.get(KEY_GLUCOSE_HIGH_PREFIX + type), DEFAULT_GLUCOSE_HIGH));
        }

        return new MealStructureThresholds(
                categories(source.get(KEY_STAPLE_CATEGORIES), Set.of(1)),
                categories(source.get(KEY_VEG_CATEGORIES), Set.of(3)),
                categories(source.get(KEY_PROTEIN_CATEGORIES), Set.of(2, 5, 6)),
                decimal(source.get(KEY_STAPLE_WEIGHT_MAX_G), DEFAULT_STAPLE_WEIGHT_MAX_G),
                decimal(source.get(KEY_STAPLE_CARB_RATIO_MAX), DEFAULT_STAPLE_CARB_RATIO_MAX),
                decimal(source.get(KEY_VEG_REQUIRED_CARB_MIN_G), DEFAULT_VEG_REQUIRED_CARB_MIN_G),
                integer(source.get(KEY_LOW_CONFIDENCE), DEFAULT_LOW_CONFIDENCE),
                Map.copyOf(warnByType),
                Map.copyOf(highByType),
                !"0".equals(source.getOrDefault(KEY_GLUCOSE_PENDING_REVIEW, "1")));
    }

    /** 餐前血糖「偏高」阈值；类型未填（null）时按 0（未填）取，保证一定有值。 */
    public BigDecimal glucoseWarn(int diabetesType) {
        return glucoseWarnByType.getOrDefault(normalizeType(diabetesType), DEFAULT_GLUCOSE_WARN);
    }

    /** 餐前血糖「过高」阈值；类型未填（null）时按 0（未填）取。 */
    public BigDecimal glucoseHigh(int diabetesType) {
        return glucoseHighByType.getOrDefault(normalizeType(diabetesType), DEFAULT_GLUCOSE_HIGH);
    }

    /** 超出取值域的类型一律按「未填(0)」处理，避免脏数据取不到阈值。 */
    public static int normalizeType(Integer diabetesType) {
        return diabetesType != null && DIABETES_TYPES.contains(diabetesType) ? diabetesType : 0;
    }

    /** 解析 "1,2,5" 形式的大类集合；空/非法时用兜底集合。 */
    private static Set<Integer> categories(String raw, Set<Integer> fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        Set<Integer> parsed = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                parsed.add(Integer.parseInt(trimmed));
            } catch (NumberFormatException ignored) {
                // 单个脏值不影响其余大类
            }
        }
        return parsed.isEmpty() ? fallback : Set.copyOf(parsed);
    }

    private static BigDecimal decimal(String raw, BigDecimal fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int integer(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
