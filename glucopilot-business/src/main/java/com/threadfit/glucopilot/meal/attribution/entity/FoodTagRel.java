package com.threadfit.glucopilot.meal.attribution.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 成分属性标签关联实体（food_tag_rel，见 V122）。
 * <p>挂在现有营养库 food_nutrition 上，不新建平行成分库。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("food_tag_rel")
public class FoodTagRel extends BaseEntity {

    /** food_nutrition.id */
    private Long foodId;

    /** food_tag.tag_code */
    private String tagCode;

    /** MANUAL / RULE */
    private String source;

    /** 标签置信 0-100，兜底规则派生时偏低 */
    private Integer confidenceLevel;
}
