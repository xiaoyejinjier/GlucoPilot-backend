package com.threadfit.glucopilot.meal.attribution.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 成分别名实体（food_alias，见 V122）。
 * <p>仅用于库匹配，不做展示。别名归一化复用 MealFoodCatalogService.normalizeName。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("food_alias")
public class FoodAlias extends BaseEntity {

    /** food_nutrition.id */
    private Long foodId;

    /** 原始别名 */
    private String alias;

    /** 归一化别名 */
    private String aliasNorm;
}
