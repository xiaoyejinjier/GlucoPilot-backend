package com.threadfit.glucopilot.meal.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

/**
 * 饮食明细实体（meal_food_item，见 V1 L499-523）。
 * 隶属于主记录（mealId）；每次保存按旧删新建重建，sortNo 为顺序序号。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("meal_food_item")
public class MealFoodItem extends BaseEntity {

    private Long mealId;
    /** 营养库食物 ID，可空 = 手输 */
    private Long foodId;
    /** 食物名称快照（必填） */
    private String foodName;
    /** 所属菜品名（食材级拆分后的分组名），可空；NULL=无分组信息（V99 之前的历史行） */
    private String dishName;
    /** 主料 / 配料：MAIN|SEASONING，可空（V99） */
    private String itemRole;
    /** 烹饪方式：炒/炸/煎/烤/蒸/煮/炖/凉拌/生食/其他，可空（V99） */
    private String cookMethod;
    /** 成分归一化键：F:{foodId} 或 N:{归一化名}#{分类}，可空（V122） */
    private String ingredientKey;
    /** 保存时点的标签快照，逗号分隔，可空（V122）；null=历史行未打标 */
    private String tagCodes;
    /** 克重快照 */
    private BigDecimal weightG;
    /** 碳水克数快照 */
    private BigDecimal carbsG;
    /** 热量（kcal）快照 */
    private BigDecimal caloriesKcal;
    /**
     * 每 100g 碳水快照（V129，展示用；历史行为 null，读路径反算）。
     * 默认驼峰会映射成 carbs_per100g，与 DDL 的 carbs_per_100g 不一致，必须显式指定列名。
     */
    @TableField("carbs_per_100g")
    private BigDecimal carbsPer100g;
    /** 每 100g 热量快照（V129，展示用；历史行为 null，读路径反算）。同上，需显式映射。 */
    @TableField("calories_per_100g")
    private BigDecimal caloriesPer100g;
    /** 明细顺序（0 起） */
    private Integer sortNo;
    /** 营养库待审行 ID（AI 估算在 food_nutrition 的草稿行），可空 */
    private Long libraryFoodId;
    /** 食物大类 1-9，可空 */
    private Integer categoryCode;
    /** GI 快照，可空 */
    private BigDecimal giValue;
    /** GI 来源：LIBRARY|CATEGORY_FALLBACK|NONE，可空 */
    private String giSource;
    /** 营养来源：LIBRARY|AI_ESTIMATE|MANUAL|UNKNOWN，可空 */
    private String nutritionSource;
    /** 识别时营养库匹配状态：AVAILABLE|PENDING_REVIEW|UNRESOLVED，可空（V90，3b2 起写入） */
    private String libraryStatus;
    /** 识别置信度 0-100，可空 */
    private Integer confidence;
    /** 是否人工修正：0否1是，可空；用 Integer 而非 boolean，避免 MyBatis-Plus 属性名解析问题 */
    private Integer userCorrected;
    /** 份量倍数，默认 1.00 */
    private BigDecimal portionRatio;
    /** 单项结论档位 LOW|MODERATE|HIGH|UNKNOWN，可空 */
    private String adviceTier;
    /** 单项规则原因码，可空 */
    private String adviceReasonCode;
    /** 单项通用建议文案，可空 */
    private String adviceText;
}
