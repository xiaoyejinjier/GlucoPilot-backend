package com.threadfit.glucopilot.profile.health.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 健康档案实体（表 user_health），单行表、一用户一份活跃档案。
 * 字段说明：
 * - user_id            归属用户；
 * - diabetes_type      糖尿病类型 0未填/1一型/2二型/3妊娠/4其他；
 * - diabetes_type_text 类型展示文案，由服务端按 diabetes_type 派生写入；
 * - diagnosed_ym       确诊年月，CHAR(7) 格式 YYYY-MM；
 * - age                年龄；
 * - medication         用药情况；
 * - exercise_habit     运动习惯；
 * - height_cm          身高 cm（可空，50~250）；
 * - weight_kg          体重 kg（可空，20.0~300.0，一位小数）；
 * - target_fasting     空腹血糖目标，DECIMAL(4,1) 范围 1.0~33.3 mmol/L；
 * - target_postprandial 餐后血糖目标，DECIMAL(4,1) 范围 1.0~33.3 mmol/L；
 * 唯一约束 uk_user_active(user_id, is_deleted) 保证一用户一份活跃档案。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("user_health")
public class UserHealth extends BaseEntity {

    private Long userId;
    private Integer diabetesType;
    private String diabetesTypeText;
    private String diagnosedYm;
    private Integer age;
    private String medication;
    private String exerciseHabit;
    private Integer heightCm;
    private BigDecimal weightKg;
    private BigDecimal targetFasting;
    private BigDecimal targetPostprandial;

    /** 血糖控制目标人群（0一般/1较严格/2较宽松/3妊娠期；默认 0=一般）。独立于 diabetesType。 */
    private Integer glucoseGoalProfile;

    /** 出生日期（唯一数据源）；仅年月精度时存当月 1 日。 */
    private LocalDate birthDate;

    /** 生日精度 0仅年月/1年月日（由服务端按 birthDate 格式派生）。 */
    private Integer birthPrecision;

    /** 血型 0未知/1A/2B/3AB/4O。 */
    private Integer bloodType;

    /** 居住地。 */
    private String residence;

    /** 职业。 */
    private String occupation;
}
