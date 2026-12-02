package com.threadfit.glucopilot.user.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 管理端 C 端用户查询与状态管理 DTO。 */
public final class AdminUserDtos {

    private AdminUserDtos() {
    }

    @Data
    @Builder
    public static class UserItem {
        private String id;
        private String username;
        private String nickname;
        private String avatarText;
        /** 仅user:manage接口返回绑定手机号，不进入公开社区资料。 */
        private String phone;
        private String phoneMasked;
        /** 按 user_health.birth_date 实时派生；无生日回退库中 age，两者皆无为 null */
        private Integer age;
        private String diabetesTypeText;
        private Integer accountStatus;
        private LocalDateTime registeredAt;
        private LocalDateTime lastActiveAt;
        private Long recordCount;
        private Long mealCount;
        private Integer complianceRate;

        /* ---------- 注销字段（仅 accountStatus=4 且存在活跃凭据时有值） ---------- */

        /** 注销申请时间（来自 user_account_cancellation.requested_at，仅用于展示）。 */
        private LocalDateTime cancelApplyTime;
        /** 可恢复截止时间 epoch ms（isolate_until）；窗口结束后登录/管理端均不可恢复。 */
        private Long cancelDeadlineAt;
        /** Worker 可清理时间 epoch ms（isolate_until + safety-margin）。 */
        private Long cancelPurgeEligibleAt;
        /** 当前是否仍在可恢复窗口内（服务端判定，避免客户端时钟漂移）。 */
        private Boolean cancelRecoverable;
        /** 是否已超过安全边际仍未被清理（前端红色提示依据）。 */
        private Boolean cancelPurgeOverdue;
        /** 恢复后的账号状态（凭据表 pre_status：0/1）。 */
        private Integer recoverToStatus;
        /** 注销原因 1不再使用/2隐私/3体验/4其他；取自活跃凭据，无则 null。 */
        private Integer cancelReasonCode;
        /** 注销验证通道 1短信/2邮箱/3微信；取自活跃凭据，无则 null。 */
        private Integer cancelVerifyChannel;
        /** 注销执行完成时间；仅详情接口、已注销(3)账号有值，列表恒为 null。 */
        private LocalDateTime cancelExecutedAt;
    }

    @Data
    public static class StatusRequest {
        /** 用户管理页面仅允许禁用（0）或恢复正常（1）。 */
        @NotNull
        @Min(0)
        @Max(1)
        private Integer accountStatus;
    }

    @Data
    @Builder
    public static class UpdatedResult {
        private Boolean updated;
    }

    /** 管理端取消注销：备注必填 8–200 字，仅进审计，禁止放健康内容。 */
    @Data
    public static class RecoverRequest {
        @NotBlank(message = "备注不能为空")
        @Size(min = 8, max = 200, message = "备注需 8–200 字")
        private String remark;
    }

    @Data
    @Builder
    public static class RecoverResult {
        private Boolean recovered;
        private Integer accountStatus;
        private LocalDateTime recoveredAt;
    }

    /**
     * 管理端注销记录（GET /admin/v1/users/{id}/cancellation）。
     *
     * <p>纯只读：current 为当前活跃凭据（无则 null），history / logs 各取最近 20 条按时间倒序。
     * 时间戳统一 epoch 毫秒（与列表/详情的 ISO {@code LocalDateTime} 字段分开处理，不混用）。
     */
    @Data
    @Builder
    public static class CancellationTrace {
        private CancellationCurrent current;
        private List<CancellationHistory> history;
        private List<CancellationLog> logs;
    }

    /** 当前活跃凭据：口径与列表 cancel* 字段一致，服务端判定可恢复与超期。 */
    @Data
    @Builder
    public static class CancellationCurrent {
        private Long cancellationId;
        private Integer status;
        private Integer mode;
        private Integer reasonCode;
        private Integer verifyChannel;
        private Long requestedAt;
        private Long isolateUntil;
        private Boolean recoverable;
        private Long purgeEligibleAt;
        private Boolean purgeOverdue;
        private Integer preStatus;
    }

    /** 历史凭据：含恢复/执行终态时间，供「已注销」账号回溯申请原因。 */
    @Data
    @Builder
    public static class CancellationHistory {
        private Long cancellationId;
        private Integer status;
        private Long requestedAt;
        private Long recoveredAt;
        private Long executedAt;
        private Integer reasonCode;
    }

    /** 注销审计事件：actionType 见 UserCancelLogEntity 常量，operatorType 为字符串枚举。 */
    @Data
    @Builder
    public static class CancellationLog {
        private String actionType;
        private Integer fromStatus;
        private Integer toStatus;
        private String operatorType;
        private Long operatorId;
        private String remark;
        private Long createdAt;
    }

    /**
     * 管理端健康档案详情（GET /admin/v1/users/{id}/archive）。
     * 只读出参：owner/profile/mealSummary 取业务库真实数据；
     * height/weight 取自 user_health（profile.health 域），summary（AI 小结）待接入，为 TODO。
     */
    @Data
    @Builder
    public static class Archive {
        private String userId;
        private Owner owner;
        private Profile profile;
        /** 近 7 日：按天均值与达标率（仅含有记录的天） */
        private List<TrendPoint> trend;
        /** 近 7 日：各血糖节点均值与样本数（节点名为字典值） */
        private List<NodeStat> nodeStats;
        private MealSummary mealSummary;
        /** AI 档案小结，暂无数据源，返回 null */
        private String summary;
    }

    @Data
    @Builder
    public static class Owner {
        private String nickname;
        /** 仅返回脱敏手机号 */
        private String phoneMasked;
        /** 按 user_health.birth_date 实时派生；无生日回退库中 age，两者皆无为 null */
        private Integer age;
        /** 性别 0 未填写 / 1 男 / 2 女；取自 user_profile.gender，与 C 端同口径 */
        private Integer gender;
        /** 性别文案，由服务端派生；资料缺失/越界为 null */
        private String genderText;
        private String diabetesTypeText;
        private LocalDateTime registeredAt;
    }

    @Data
    @Builder
    public static class Profile {
        /** 出生日期 ISO（YYYY-MM-DD，仅年月精度也补 -01）；与 C 端 HealthView.birthDate 同口径 */
        private String birthDate;
        /** 生日精度 0 仅年月 / 1 年月日；无生日为 null */
        private Integer birthPrecision;
        /** 血型 0 未知 / 1 A / 2 B / 3 AB / 4 O；未填写为 null */
        private Integer bloodType;
        /** 血型文案，由服务端按 bloodType 派生；未填写为 null */
        private String bloodTypeText;
        /** 居住地；未填写为 null */
        private String residence;
        /** 职业；未填写为 null */
        private String occupation;
        /** 身高 cm；来自 user_health.height_cm，未填写为 null */
        private Integer height;
        /** 体重 kg（一位小数）；来自 user_health.weight_kg，未填写为 null */
        private BigDecimal weight;
        private String medication;
        private String exerciseHabit;
        /** 确诊年月 YYYY-MM */
        private String diagnosedYm;
    }

    @Data
    @Builder
    public static class TrendPoint {
        private LocalDate date;
        private BigDecimal avg;
        /** 达标率（%），区间 [3.9, 7.8) */
        private Integer okRate;
    }

    @Data
    @Builder
    public static class NodeStat {
        private String node;
        private String nodeName;
        private BigDecimal avg;
        private Integer samples;
    }

    @Data
    @Builder
    public static class MealSummary {
        private Integer recordDays;
        private BigDecimal avgCarbsG;
        private BigDecimal avgCal;
        private List<String> topFoods;
    }
}
