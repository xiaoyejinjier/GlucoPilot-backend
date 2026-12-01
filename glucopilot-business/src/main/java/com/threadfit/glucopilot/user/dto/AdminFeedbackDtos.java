package com.threadfit.glucopilot.user.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/** 管理端反馈查询与审批 DTO。 */
public final class AdminFeedbackDtos {

    private AdminFeedbackDtos() {}

    @Data
    @Builder
    public static class FeedbackItem {
        private String id;
        private String userId;
        private String userName;

        /** 仅返回脱敏手机号。 */
        private String contact;

        private Integer feedbackType;
        private String feedbackTypeName;
        private String deviceId;
        private String deviceName;
        private String deviceDescription;
        private String contentText;
        private Integer replyStatus;
        private String officialReply;
        private LocalDateTime createdAt;
        private LocalDateTime repliedAt;
    }

    @Data
    public static class ReplyRequest {
        /** 仅兼容旧客户端；是否完成由官方回复决定，成功回复固定写2。 */
        @Min(0)
        @Max(3)
        private Integer replyStatus;

        @NotBlank
        @Size(max = 1000)
        private String officialReply;
    }

    @Data
    @Builder
    public static class ReplyResult {
        private Boolean updated;
    }
}
