package com.threadfit.glucopilot.meal.attribution.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.meal.attribution.entity.FoodTagRel;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/**
 * 成分属性标签关联 Mapper。
 * <p>由 adapter 的 {@code @MapperScan} 统一注册，无需 {@code @Mapper} 注解。
 * <p><b>关联表一律物理删除</b>：{@code uk_ftr_food_tag (food_id, tag_code)} 不含 is_deleted，
 * 而实体继承的 {@code isDeleted} 带 {@code @TableLogic}，MyBatis-Plus 内置 delete 会退化成软删并占住唯一键，
 * 因此删除只能走本接口的手写 {@code DELETE FROM}。
 */
public interface FoodTagRelMapper extends BaseMapper<FoodTagRel> {

    /** 批量查询多个食物的有效标签关联，供列表页一次组装，避免 N+1。 */
    List<FoodTagRel> selectByFoodIds(@Param("foodIds") Collection<Long> foodIds);

    /** 物理删除单个食物的指定标签（取消打标）。 */
    int deleteByFoodIdAndTag(@Param("foodId") Long foodId, @Param("tagCode") String tagCode);

    /** 物理删除单个食物的全部标签（删除食物时清理孤儿关联）。 */
    int deleteByFoodId(@Param("foodId") Long foodId);

    /** 按标签聚合被引用食物数，只统计未删除食物。 */
    List<FoodTagUsage> selectFoodCounts();
}
