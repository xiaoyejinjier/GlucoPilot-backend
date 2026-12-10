package com.threadfit.glucopilot.meal.composition;

import com.threadfit.glucopilot.ai.business.meal.service.MealFoodCatalogService;
import com.threadfit.glucopilot.meal.composition.dto.MealCompositionDtos;
import com.threadfit.glucopilot.meal.support.IngredientKeyUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把扁平明细组装成“食材营养卡 + 菜品成分”两层结构。
 *
 * <p>纯函数：不查库、不感知用户，输入是详情行或识别行映射出的 {@link ItemRow}。
 * 识别预览与保存详情共用同一套规则，避免前端实现两遍。</p>
 */
public final class MealCompositionAssembler {

    private static final String NOTE = "烹调油为按做法估算，单列展示，未计入已保存的整餐合计。";
    private static final String OIL_TYPE = "COOKING_OIL";
    private static final String OIL_LABEL = "烹调油估算";
    private static final String SOURCE_AI_ESTIMATE = "AI_ESTIMATE";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private MealCompositionAssembler() {}

    /**
     * 两层结构的统一输入。
     *
     * <p>用 record 而不是直接吃实体，是为了让详情行（{@code MealFoodItem}）与识别行
     * （{@code MealAnalysisDtos.Item}）各自映射，组装逻辑只写一份。</p>
     */
    public record ItemRow(
            String foodName,
            String dishName,
            String role,
            String cookMethod,
            BigDecimal weightG,
            BigDecimal carbsG,
            BigDecimal caloriesKcal,
            BigDecimal carbsPer100g,
            BigDecimal caloriesPer100g,
            BigDecimal giValue,
            String ingredientKey,
            Long libraryFoodId,
            Integer categoryCode,
            String nutritionSource,
            String libraryStatus,
            List<String> tagCodes,
            int sortNo) {}

    /**
     * @param tagNames 标签编码 → 展示名（取自 food_tag 字典，含停用标签）；未命中时回退为编码本身
     */
    public static MealCompositionDtos.Composition assemble(
            List<ItemRow> rows, CookAdjustRuleSet rules, Map<String, String> tagNames) {
        CookAdjustRuleSet effective = rules == null ? CookAdjustRuleSet.defaults() : rules;
        if (rows == null || rows.isEmpty()) {
            return MealCompositionDtos.Composition.builder()
                    .ingredientCards(List.of())
                    .dishes(List.of())
                    .estimatedCarbsG(null)
                    .estimatedCaloriesKcal(null)
                    .partial(false)
                    .adjustRuleVersion(effective.version())
                    .note(NOTE)
                    .build();
        }

        List<MealCompositionDtos.IngredientCard> cards = buildCards(rows, tagNames);
        List<MealCompositionDtos.DishNutrition> dishes = buildDishes(rows, effective);

        return MealCompositionDtos.Composition.builder()
                .ingredientCards(cards)
                .dishes(dishes)
                .estimatedCarbsG(sumDish(dishes, false))
                .estimatedCaloriesKcal(sumDish(dishes, true))
                .partial(dishes.stream().anyMatch(d -> Boolean.TRUE.equals(d.getPartial())))
                .adjustRuleVersion(effective.version())
                .note(NOTE)
                .build();
    }

    private static List<MealCompositionDtos.IngredientCard> buildCards(
            List<ItemRow> rows, Map<String, String> tagNames) {
        Map<String, MealCompositionDtos.IngredientCard> cards = new LinkedHashMap<>();
        Map<String, String> names = tagNames == null ? Map.of() : tagNames;
        for (ItemRow row : rows) {
            String key = cardKey(row);
            if (key == null || cards.containsKey(key)) {
                continue;
            }
            List<String> codes = row.tagCodes() == null ? List.of() : row.tagCodes();
            List<String> labels =
                    codes.stream()
                            .map(code -> names.getOrDefault(code, code))
                            .toList();
            cards.put(
                    key,
                    MealCompositionDtos.IngredientCard.builder()
                            .key(key)
                            .foodName(row.foodName())
                            .categoryCode(row.categoryCode())
                            .carbsPer100g(
                                    firstNonNull(
                                            row.carbsPer100g(),
                                            per100g(row.carbsG(), row.weightG())))
                            .caloriesPer100g(
                                    firstNonNull(
                                            row.caloriesPer100g(),
                                            per100g(row.caloriesKcal(), row.weightG())))
                            .giValue(row.giValue())
                            .nutritionSource(row.nutritionSource())
                            .libraryStatus(row.libraryStatus())
                            .tagCodes(List.copyOf(codes))
                            .tags(labels)
                            .build());
        }
        return new ArrayList<>(cards.values());
    }

    private static List<MealCompositionDtos.DishNutrition> buildDishes(
            List<ItemRow> rows, CookAdjustRuleSet rules) {
        Map<String, DishAcc> groups = new LinkedHashMap<>();
        for (ItemRow row : rows) {
            String dishKey = dishKey(row);
            DishAcc acc = groups.computeIfAbsent(dishKey, k -> new DishAcc(k, dishName(row)));
            acc.rows.add(row);
        }

        List<MealCompositionDtos.DishNutrition> dishes = new ArrayList<>();
        for (DishAcc acc : groups.values()) {
            String cookMethod = chooseCookMethod(acc.rows, rules);
            CookAdjustRuleSet.Rule rule = rules.find(cookMethod);
            MealCompositionDtos.Totals totals = totals(acc.rows);
            MealCompositionDtos.Adjustment oil = oil(rule);
            boolean partial = acc.rows.stream().anyMatch(MealCompositionAssembler::rowPartial);
            dishes.add(
                    MealCompositionDtos.DishNutrition.builder()
                            .dishKey(acc.key)
                            .dishName(acc.name)
                            .cookMethod(cookMethod)
                            .ingredients(ingredients(acc.rows))
                            .totals(totals)
                            .oil(oil)
                            .estimatedTotals(estimated(totals, oil))
                            .dilutedByWater(rule.dilutedByWater())
                            .note(rule.note())
                            .partial(partial)
                            .build());
        }
        return dishes;
    }

    private static List<MealCompositionDtos.DishIngredient> ingredients(List<ItemRow> rows) {
        List<MealCompositionDtos.DishIngredient> list = new ArrayList<>(rows.size());
        for (ItemRow row : rows) {
            list.add(
                    MealCompositionDtos.DishIngredient.builder()
                            .foodName(row.foodName())
                            .role(row.role())
                            .weightG(row.weightG())
                            .carbsG(row.carbsG())
                            .caloriesKcal(row.caloriesKcal())
                            .carbsPer100g(
                                    firstNonNull(
                                            row.carbsPer100g(),
                                            per100g(row.carbsG(), row.weightG())))
                            .caloriesPer100g(
                                    firstNonNull(
                                            row.caloriesPer100g(),
                                            per100g(row.caloriesKcal(), row.weightG())))
                            .ingredientKey(row.ingredientKey())
                            .build());
        }
        return list;
    }

    private static MealCompositionDtos.Adjustment oil(CookAdjustRuleSet.Rule rule) {
        if (!rule.hasOil()) {
            return null;
        }
        return MealCompositionDtos.Adjustment.builder()
                .type(OIL_TYPE)
                .label(OIL_LABEL)
                .weightG(rule.oilG())
                .carbsG(BigDecimal.ZERO)
                .caloriesKcal(scale1(rule.oilCaloriesKcal()))
                .estimated(true)
                .build();
    }

    private static MealCompositionDtos.Totals estimated(
            MealCompositionDtos.Totals totals, MealCompositionDtos.Adjustment oil) {
        if (oil == null) {
            return totals;
        }
        BigDecimal calories =
                totals.getCaloriesKcal() == null
                        ? null
                        : scale1(totals.getCaloriesKcal().add(oil.getCaloriesKcal()));
        return MealCompositionDtos.Totals.builder()
                .weightG(totals.getWeightG())
                .carbsG(totals.getCarbsG())
                .caloriesKcal(calories)
                .build();
    }

    private static MealCompositionDtos.Totals totals(List<ItemRow> rows) {
        return MealCompositionDtos.Totals.builder()
                .weightG(sum(rows.stream().map(ItemRow::weightG).toList()))
                .carbsG(sum(rows.stream().map(ItemRow::carbsG).toList()))
                .caloriesKcal(sum(rows.stream().map(ItemRow::caloriesKcal).toList()))
                .build();
    }

    private static boolean rowPartial(ItemRow row) {
        return row.weightG() == null || row.carbsG() == null || row.caloriesKcal() == null;
    }

    private static String chooseCookMethod(List<ItemRow> rows, CookAdjustRuleSet rules) {
        String selected = null;
        BigDecimal bestOil = null;
        for (ItemRow row : rows) {
            String method = MealFoodCatalogService.normalizeCookMethod(row.cookMethod());
            if (method == null) {
                continue;
            }
            BigDecimal oil = rules.find(method).oilG();
            if (selected == null || (oil != null && (bestOil == null || oil.compareTo(bestOil) > 0))) {
                selected = method;
                bestOil = oil;
            }
        }
        return selected;
    }

    private static String dishKey(ItemRow row) {
        String dish = MealFoodCatalogService.normalizeDishName(row.dishName());
        return dish == null ? "item:" + row.sortNo() : "dish:" + dish;
    }

    private static String dishName(ItemRow row) {
        String dish = MealFoodCatalogService.normalizeDishName(row.dishName());
        return dish == null ? row.foodName() : dish;
    }

    private static String cardKey(ItemRow row) {
        if (row.ingredientKey() != null && !row.ingredientKey().isBlank()) {
            return row.ingredientKey();
        }
        String key =
                IngredientKeyUtils.of(
                        row.libraryFoodId(),
                        row.foodName(),
                        row.categoryCode(),
                        row.nutritionSource());
        if (key != null) {
            return key;
        }
        // AI 估算行的 ingredient_key 有意为 null（不入跨餐聚合），展示层退化为名称+分类去重
        if (!SOURCE_AI_ESTIMATE.equals(row.nutritionSource())) {
            return null;
        }
        String name = MealFoodCatalogService.normalizeName(row.foodName());
        if (name.isEmpty()) {
            return null;
        }
        return "N:" + name + "#" + (row.categoryCode() == null ? "" : row.categoryCode());
    }

    private static BigDecimal sumDish(
            List<MealCompositionDtos.DishNutrition> dishes, boolean calories) {
        List<BigDecimal> values =
                dishes.stream()
                        .map(
                                d ->
                                        calories
                                                ? d.getEstimatedTotals().getCaloriesKcal()
                                                : d.getTotals().getCarbsG())
                        .toList();
        return sum(values);
    }

    private static BigDecimal sum(List<BigDecimal> values) {
        BigDecimal total = null;
        for (BigDecimal value : values) {
            if (value == null) {
                continue;
            }
            total = total == null ? value : total.add(value);
        }
        return total == null ? null : scale1(total);
    }

    /** 份量值反算每 100g；重量为空或 ≤0 时返回 null。 */
    public static BigDecimal per100g(BigDecimal value, BigDecimal weight) {
        if (value == null || weight == null || weight.signum() <= 0) {
            return null;
        }
        return value.multiply(HUNDRED).divide(weight, 1, RoundingMode.HALF_UP);
    }

    private static BigDecimal firstNonNull(BigDecimal first, BigDecimal second) {
        return first != null ? first : second;
    }

    private static BigDecimal scale1(BigDecimal value) {
        return value.setScale(1, RoundingMode.HALF_UP);
    }

    private static final class DishAcc {
        private final String key;
        private final String name;
        private final List<ItemRow> rows = new ArrayList<>();

        private DishAcc(String key, String name) {
            this.key = key;
            this.name = name;
        }
    }
}
