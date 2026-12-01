package com.threadfit.glucopilot.profile.health.dto;

import com.threadfit.glucopilot.profile.health.constant.ProfileHealthConstant;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;

/** 健康档案 DTO：2.8 全量保存请求与 /users/me 聚合视图。 */
public final class HealthDtos {

    private HealthDtos() {
    }

    /**
     * 全量保存请求（PUT /health-profile）。
     * null 语义：字段不传或传 null/空白，表示"清空该项恢复未填写"（服务端会显式置空）。
     * 例外（历史兼容，为 null 表示"不修改"）：glucoseGoalProfile、birthDate、birthPrecision、
     * bloodType、residence、occupation——旧版本客户端全量提交不带这些字段时不得静默重置。
     * 清空方式：birthDate/residence/occupation 用空串；bloodType 用 0；birthPrecision 随 birthDate 派生。
     * 校验：diabetesType ∈ [0,4]；diagnosedYm 须为 YYYY-MM 且不得晚于当前月(应用层 40001)；
     * targetFasting / targetPostprandial ∈ [1.0, 33.3] mmol/L；glucoseGoalProfile ∈ [0,3]；
     * birthDate 格式/真实日期/上下限由 AgeCalculator 校验；文本类字段带长度上限。
     */
    @Data
    public static class HealthSaveRequest {
        /** 糖尿病类型（CodeEnum.DiabetesType）：0未填/1一型/2二型/3妊娠/4其他；不传按未填写(0)处理。 */
        @Min(0)
        @Max(4)
        private Integer diabetesType;

        /** 兼容字段：展示文案由服务端按 diabetesType 派生，忽略客户端传入。 */
        @Size(max = 32)
        private String diabetesTypeText;

        /** YYYY-MM，不得晚于当前月。 */
        @Pattern(regexp = ProfileHealthConstant.DIAGNOSED_YM_PATTERN, message = "确诊时间须为 YYYY-MM 格式（如 2021-06）")
        private String diagnosedYm;

        @Min(value = ProfileHealthConstant.AGE_MIN, message = "年龄不能小于 1 岁")
        @Max(value = ProfileHealthConstant.AGE_MAX, message = "年龄不能大于 150 岁")
        private Integer age;

        @Size(max = 256, message = "用药信息不能超过 256 个字符")
        private String medication;

        @Size(max = 256, message = "运动习惯不能超过 256 个字符")
        private String exerciseHabit;

        /** 身高 cm；null/空白 = 清空。 */
        @Min(value = ProfileHealthConstant.HEIGHT_MIN, message = "身高不能小于 50 cm")
        @Max(value = ProfileHealthConstant.HEIGHT_MAX, message = "身高不能大于 250 cm")
        private Integer height;

        /** 体重 kg（一位小数）；null = 清空。 */
        @DecimalMin(value = ProfileHealthConstant.WEIGHT_MIN, message = "体重不能小于 20.0 kg")
        @DecimalMax(value = ProfileHealthConstant.WEIGHT_MAX, message = "体重不能大于 300.0 kg")
        private BigDecimal weight;

        @DecimalMin(value = ProfileHealthConstant.TARGET_MIN, message = "空腹目标血糖不能低于 1.0 mmol/L")
        @DecimalMax(value = ProfileHealthConstant.TARGET_MAX, message = "空腹目标血糖不能高于 33.3 mmol/L")
        private BigDecimal targetFasting;

        @DecimalMin(value = ProfileHealthConstant.TARGET_MIN, message = "餐后目标血糖不能低于 1.0 mmol/L")
        @DecimalMax(value = ProfileHealthConstant.TARGET_MAX, message = "餐后目标血糖不能高于 33.3 mmol/L")
        private BigDecimal targetPostprandial;

        /** 血糖控制目标人群（0一般/1较严格/2较宽松/3妊娠期）；null = 不修改（例外于全量保存的 null=清空）。 */
        @Min(value = ProfileHealthConstant.GOAL_PROFILE_MIN, message = "血糖控制目标人群取值须在 0~3 之间")
        @Max(value = ProfileHealthConstant.GOAL_PROFILE_MAX, message = "血糖控制目标人群取值须在 0~3 之间")
        private Integer glucoseGoalProfile;

        /** 出生日期（YYYY-MM 或 YYYY-MM-DD）；null=不修改，""=清空生日与派生年龄。格式/范围由服务端校验。 */
        private String birthDate;

        /** 生日精度：由服务端按 birthDate 格式派生，忽略客户端传值（与 diabetesTypeText 惯例一致）。 */
        private Integer birthPrecision;

        /** 血型 0未知/1A/2B/3AB/4O；null=不修改，0=未知/清空。 */
        @Min(value = 0, message = "血型取值须在 0~4 之间")
        @Max(value = 4, message = "血型取值须在 0~4 之间")
        private Integer bloodType;

        /** 居住地；null=不修改，""=清空。 */
        @Size(max = 64, message = "居住地不能超过 64 个字符")
        private String residence;

        /** 职业；null=不修改，""=清空。 */
        @Size(max = 32, message = "职业不能超过 32 个字符")
        private String occupation;
    }

    /** 健康档案聚合视图，供 /users/me 幂等返回保存/读取结果。 */
    @Data
    @Builder
    public static class HealthView {
        private String id;
        private Integer diabetesType;
        private String diabetesTypeText;
        private String diagnosedYm;
        private Integer age;
        private String medication;
        private String exerciseHabit;
        private Integer height;
        private BigDecimal weight;
        private BigDecimal targetFasting;
        private BigDecimal targetPostprandial;
        private Integer glucoseGoalProfile;
        private String birthDate;
        private Integer birthPrecision;
        private Integer bloodType;
        private String bloodTypeText;
        private String residence;
        private String occupation;
    }

    /** 局部更新请求（PATCH /health-profile），个人信息页只改出生年月时使用；null=不修改，""=清空。 */
    @Data
    public static class HealthPatchRequest {
        /** 出生日期（YYYY-MM 或 YYYY-MM-DD）；null=不修改，""=清空。 */
        private String birthDate;

        /** 生日精度：由服务端按 birthDate 格式派生，忽略客户端传值。 */
        private Integer birthPrecision;
    }
}
