package com.threadfit.glucopilot.profile.health.mapper;

import com.threadfit.glucopilot.profile.health.entity.UserHealthChange;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code user_health_change} 变更审计表的只读接口。
 *
 * <p>该表目前只有读方（问诊结果摘要的「用药聚合」要读 {@code field_code='medication'} 的窗口内变更），
 * 还没有写入方：现有「健康档案」更新链路（{@code HealthProfileService}）尚未把每次改动落进这张审计表。
 * 因此查询结果通常是空列表——这是<b>诚实的现状</b>，摘要会据实写成「窗口内无用药变更记录」，而不是
 * 编造一条变更。等档案更新链路接入审计写入后，本查询会自动带上真实轨迹，无需改动这里。</p>
 */
@Mapper
public interface UserHealthChangeMapper {

    /**
     * 查某用户自 {@code since} 以来、字段编码为 {@code fieldCode}（如 {@code medication}）的变更轨迹，
     * 按时间倒序，最多 {@code limit} 条。
     *
     * @param userId    用户 ID（{@code user_health_change.user_id}）
     * @param fieldCode 字段编码（稳定编码，与档案字段注册表一致），例如 {@code medication}
     * @param since     起始时间（含），只取这个时间之后的变更
     * @param limit     最多返回条数，防止窗口内异常多
     * @return 变更轨迹（倒序）；没有记录时返回空列表
     */
    @Select("SELECT gmt_create, old_value, new_value, change_source "
            + "FROM user_health_change "
            + "WHERE user_id = #{userId} AND field_code = #{fieldCode} AND gmt_create >= #{since} "
            + "ORDER BY gmt_create DESC LIMIT #{limit}")
    List<UserHealthChange> selectFieldChanges(
            @Param("userId") long userId,
            @Param("fieldCode") String fieldCode,
            @Param("since") LocalDateTime since,
            @Param("limit") int limit);
}
