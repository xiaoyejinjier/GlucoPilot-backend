package com.threadfit.glucopilot.meal.support;

import com.threadfit.glucopilot.ai.business.meal.service.MealFoodCatalogService;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos;

/**
 * ingredient_key 生成（跨餐聚合键，方案 §3.3 / §10.1）。
 *
 * <p>save 链路（{@code MealRecordServiceImpl}）与 analyze 链路（{@code MealAnalysisTxWriter}）
 * 必须共用本方法：两处各写一份会让同一成分产出不同键，跨餐聚合直接断裂。
 *
 * <p>规则（按优先级）：
 * <ol>
 *   <li>草稿行（{@code nutritionSource=AI_ESTIMATE}）不入键，返回 {@code null}——草稿的 libraryFoodId 恒为空，
 *       必须最先判断，否则会落进下面的 N: 兜底；</li>
 *   <li>库命中 → {@code F:{foodId}}；</li>
 *   <li>未命中库 → {@code N:{归一化名}#{分类}}（分类为空时留空串）；</li>
 *   <li>归一化后空名返回 {@code null}。</li>
 * </ol>
 */
public final class IngredientKeyUtils {

    private IngredientKeyUtils() {
    }

    public static String of(MealSuitabilityDtos.ItemInput item) {
        return of(
                item.getLibraryFoodId(),
                item.getFoodName(),
                item.getCategoryCode(),
                item.getNutritionSource());
    }

    /**
     * 纯值重载：供两层展示组装器复用，避免组装器另写一份键规则。
     *
     * <p>识别链路的 libraryFoodId 是字符串，调用方先转成 Long（非数字视作 null）。</p>
     */
    public static String of(
            Long libraryFoodId, String foodName, Integer categoryCode, String nutritionSource) {
        // 草稿行必须在取 id 之前拦掉：草稿的 libraryFoodId 恒为 null，若放到下面分支判断会直接落进 N: 兜底
        if ("AI_ESTIMATE".equals(nutritionSource)) {
            return null;
        }
        if (libraryFoodId != null) {
            return "F:" + libraryFoodId;
        }
        String name = MealFoodCatalogService.normalizeName(foodName);
        if (name.isEmpty()) {
            return null;
        }
        return "N:" + name + "#" + (categoryCode == null ? "" : categoryCode);
    }
}
