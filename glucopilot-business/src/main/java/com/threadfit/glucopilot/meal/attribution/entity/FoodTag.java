package com.threadfit.glucopilot.meal.attribution.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 成分属性标签字典实体（food_tag，见 V122）。
 * <p>标签由服务端唯一派生，客户端与模型均不能提交标签。归因排序按 {@code priority} 升序。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("food_tag")
public class FoodTag extends BaseEntity {

    /** HIGH_STARCH_VEG / ADDED_SUGAR / REFINED_CARB / FRIED / HIGH_FAT_PROTEIN / FIBER */
    private String tagCode;

    /** 展示名 */
    private String tagName;

    /** CARB_QUALITY / SUGAR / FAT_PROTEIN / FIBER */
    private String tagGroup;

    /** RISK / NEUTRAL / POSITIVE */
    private String direction;

    /** 归因排序，升序优先 */
    private Integer priority;

    /** 归因文案模板，支持 {foodNames} */
    private String copyTpl;

    /** 是否启用 0否1是；用 Integer 避免 MyBatis-Plus 属性名解析问题 */
    private Integer isEnabled;
}
