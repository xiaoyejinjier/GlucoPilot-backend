package com.threadfit.glucopilot.meal.composition.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 餐食两层营养展示 DTO。
 *
 * <p>第一层 {@link Composition#getIngredientCards()}：食材属性，每 100g、同食材去重；
 * 第二层 {@link Composition#getDishes()}：这一餐里每道菜的成分、份量、做法调整。</p>
 *
 * <p>本结构只用于展示，不参与适食判定。</p>
 */
public final class MealCompositionDtos {

    private MealCompositionDtos() {}

    /** 一餐的两层营养结构。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Composition {
        /** 第一层：食材营养卡，同食材只出现一次 */
        private List<IngredientCard> ingredientCards;
        /** 第二层：按菜品归组的成分与营养 */
        private List<DishNutrition> dishes;
        /** 各菜品食材碳水之和（油为 0 碳水） */
        private BigDecimal estimatedCarbsG;
        /** 各菜品含油估算热量之和 */
        private BigDecimal estimatedCaloriesKcal;
        /** 存在缺失克重/缺失营养的明细 */
        private Boolean partial;
        /** 本次使用的做法规则版本 */
        private String adjustRuleVersion;
        /** 展示说明：油为估算、未计入已保存合计 */
        private String note;
    }

    /** 第一层：食材营养卡。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class IngredientCard {
        /** 去重键：优先 ingredientKey，AI 估算行退化为 N:名称#分类 */
        private String key;
        private String foodName;
        private Integer categoryCode;
        private BigDecimal carbsPer100g;
        private BigDecimal caloriesPer100g;
        /** 营养库 GI；无值为 null，前端显示“GI 暂无” */
        private BigDecimal giValue;
        private String nutritionSource;
        private String libraryStatus;
        private List<String> tagCodes;
        private List<String> tags;
    }

    /** 第二层：一道菜。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DishNutrition {
        private String dishKey;
        /** 展示名；dishName 为空时取食物名 */
        private String dishName;
        /** 归一化后的烹饪方式；无则为 null */
        private String cookMethod;
        private List<DishIngredient> ingredients;
        /** 只累加食材，不含油 */
        private Totals totals;
        /** 烹调油估算；无油为 null */
        private Adjustment oil;
        /** 含油估算的合计；weightG 仍只算食材 */
        private Totals estimatedTotals;
        /** 蒸/煮/炖含水提示 */
        private Boolean dilutedByWater;
        private String note;
        private Boolean partial;
    }

    /** 菜品下的一条食材明细。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DishIngredient {
        private String foodName;
        private String role;
        private BigDecimal weightG;
        private BigDecimal carbsG;
        private BigDecimal caloriesKcal;
        private BigDecimal carbsPer100g;
        private BigDecimal caloriesPer100g;
        private String ingredientKey;
    }

    /** 做法调整行（当前只有烹调油）。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Adjustment {
        private String type;
        private String label;
        private BigDecimal weightG;
        private BigDecimal carbsG;
        private BigDecimal caloriesKcal;
        private Boolean estimated;
    }

    /** 合计值。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Totals {
        private BigDecimal weightG;
        private BigDecimal carbsG;
        private BigDecimal caloriesKcal;
    }
}
