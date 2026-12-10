package com.threadfit.glucopilot.profile.health.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * {@code user_health_change} 表的只读行类型：健康档案字段的变更审计（只追加，不修改、不删除）。
 *
 * <p>该表由 {@code V112__user_health_profile_fields.sql} 建立，记录「谁在什么时候把某个档案字段
 * 从旧值改成新值」（{@code change_source} 区分 USER / ADMIN / OCR / DOCTOR）。本实体只用于
 * <b>读取</b>用药（{@code field_code='medication'}）的变更轨迹，供问诊结果摘要聚合「窗口内变更」；
 * 写审计的动作不在本实体的职责里（现有档案更新链路尚未接入该表的写入，见 {@code UserHealthChangeMapper}
 * 的类注释）。</p>
 */
@Data
public class UserHealthChange {

    /** 主键。 */
    private Long id;

    /** 变更发生时间（库时间 {@code CURRENT_TIMESTAMP(3)}）。 */
    private LocalDateTime gmtCreate;

    /** 变更前旧值；首次填写时为 null。 */
    private String oldValue;

    /** 变更后新值。 */
    private String newValue;

    /** 变更来源：USER / ADMIN / OCR / DOCTOR。 */
    private String changeSource;
}
