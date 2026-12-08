package com.threadfit.glucopilot.meal.composition.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

/**
 * 餐食做法调整规则实体（meal_cook_adjust_rule，见 V129）。
 * <p>按烹饪方式描述每道菜的烹调油估算与含水提示，供两层营养展示使用；
 * 不参与适食判定。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("meal_cook_adjust_rule")
public class MealCookAdjustRule extends BaseEntity {

    /** 烹饪方式：炒/煎/炸/烤/蒸/煮/炖/凉拌/生食/其他 */
    private String cookMethod;
    /** 每道菜烹调油估算克数 */
    private BigDecimal oilG;
    /** 每克油热量 kcal */
    private BigDecimal kcalPerG;
    /** 是否提示含水 0 否 1 是 */
    private Integer dilutedByWater;
    /** 展示提示文案 */
    private String note;
    /** 规则版本 */
    private String ruleVersion;
    /** 是否启用 0 否 1 是 */
    private Integer isEnabled;
}
