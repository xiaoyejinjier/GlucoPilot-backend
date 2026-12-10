package com.threadfit.glucopilot.meal.attribution.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.meal.attribution.entity.FoodTag;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 成分属性标签字典 Mapper。
 * <p>由 adapter 的 {@code @MapperScan} 统一注册，无需 {@code @Mapper} 注解。
 */
public interface FoodTagMapper extends BaseMapper<FoodTag> {

    /**
     * 统计编码占用情况（含已逻辑删除行）。
     * <p>{@code uk_ft_code} 不区分 is_deleted，新建标签前必须连已删除行的占用一起判断，
     * 否则会直接抛数据库唯一键异常；MyBatis-Plus 内置查询会自动过滤删除行，故走手写 SQL。
     */
    @Select("SELECT COUNT(*) FROM food_tag WHERE tag_code = #{tagCode}")
    long countByCodeIncludingDeleted(@Param("tagCode") String tagCode);
}
