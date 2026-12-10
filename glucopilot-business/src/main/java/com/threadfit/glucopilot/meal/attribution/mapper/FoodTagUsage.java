package com.threadfit.glucopilot.meal.attribution.mapper;

import lombok.Data;

/**
 * 标签被引用数量投影（food_tag_rel 按 tag_code 聚合）。
 * <p>只统计未删除食物，避免删除食物后的孤儿关联把管理端使用数算高。
 */
@Data
public class FoodTagUsage {

    /** food_tag.tag_code */
    private String tagCode;

    /** 引用了该标签的未删除食物数 */
    private Long foodCount;
}
