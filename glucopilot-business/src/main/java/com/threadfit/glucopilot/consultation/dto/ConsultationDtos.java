package com.threadfit.glucopilot.consultation.dto;

import jakarta.validation.constraints.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 问诊契约：医生审核、接诊、出单和沙箱钱包支付，不接受客户端决定收款方或金额。 */
public final class ConsultationDtos {
    public record ReadDoctorReview(@NotNull @PositiveOrZero Long version) {}
    /** 求助正文编辑：客户端不能修改患者归属、医生、接诊状态或费用。 */
    public record EditRequest(
            @NotBlank @Size(min = 4, max = 80) String title,
            @NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{0,15}") String topic,
            @NotBlank @Size(min = 10, max = 3000) String symptoms,
            @Size(max = 300) String glucoseNote,
            @Size(max = 1000) String medicationNote,
            @NotNull Boolean anonymous,
            @Size(max = 6) List<@NotNull @Positive Long> imageMediaIds,
            @NotNull @PositiveOrZero Long version) {}

    public record DeleteRequest(@NotNull @PositiveOrZero Long version) {}

    public record AdminCaseDetail(
            com.threadfit.glucopilot.consultation.entity.ConsultationRow request,
            List<Long> imageMediaIds) {}
    private ConsultationDtos() {}

    public record Capabilities(
            String mode,
            boolean submissionEnabled,
            boolean doctorServiceEnabled,
            boolean paymentEnabled,
            int feeCents,
            String currency,
            String paymentProvider) {}

    public record PublishRequest(
            @NotBlank @Size(min = 4, max = 80) String title,
            @NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{0,15}") String topic,
            @NotBlank @Size(min = 10, max = 3000) String symptoms,
            @Size(max = 300) String glucoseNote,
            @Size(max = 1000) String medicationNote,
            @NotNull Boolean anonymous,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String clientRequestId,
            @Size(max = 6) List<@NotNull @Positive Long> imageMediaIds) {
        public PublishRequest(
                String title,
                String topic,
                String symptoms,
                String glucoseNote,
                String medicationNote,
                Boolean anonymous,
                String clientRequestId) {
            this(
                    title,
                    topic,
                    symptoms,
                    glucoseNote,
                    medicationNote,
                    anonymous,
                    clientRequestId,
                    List.of());
        }
    }

    /** 金额、收款医生、已支付状态均不接受客户端指定。 */
    public record OrderRequest(
            @NotNull @Positive Long reportId,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String clientRequestId) {}

    public record PaymentRequest(
            @NotBlank @Pattern(regexp = "WALLET_SANDBOX") String provider,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String clientRequestId) {}

    public record DoctorApplication(
            @NotBlank @Size(max = 50) String realName,
            @NotBlank @Size(max = 120) String hospital,
            @NotBlank @Size(max = 80) String specialty,
            @NotBlank @Size(max = 80) String licenseNumber,
            @NotBlank @Size(max = 1000) String qualificationNote) {}

    public record DoctorReview(
            @NotBlank @Pattern(regexp = "APPROVED|REJECTED|DISABLED") String status,
            @NotBlank @Size(max = 500) String reviewNote,
            @NotNull @PositiveOrZero Long version) {}

    public record ReportRequest(
            @NotBlank @Size(max = 3000) String assessment,
            @NotBlank @Size(max = 2000) String medicationAdvice,
            @NotBlank @Size(max = 2000) String followUpAdvice,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String clientRequestId) {}

    public record ReportView(
            Long id,
            Long consultationId,
            boolean ready,
            String access,
            int feeCents,
            String doctorName,
            String specialty,
            String assessment,
            String medicationAdvice,
            String followUpAdvice,
            LocalDateTime createdAt) {}

    public record CaseView(
            Long id,
            String title,
            String topic,
            String status,
            String publicSummary,
            String patientName,
            boolean anonymous,
            LocalDateTime createdAt,
            String symptoms,
            String glucoseNote,
            String medicationNote,
            boolean mine,
            boolean detailsVisible,
            boolean canClaim,
            boolean canReply,
            ReportView report,
            String topicName,
            long version,
            boolean canEdit,
            boolean canDelete) {}

    /**
     * 问诊结果 AI 摘要的展示契约（病例分析）：本人与接诊医生可读。
     *
     * <p>JSON 数组字段（用药调整/生活方式建议/警惕信号）在服务层解析成强类型列表；
     * {@code dataSnapshot} 是生成时所聚合的同期健康数据快照（血糖/用药/档案），
     * 解析成 Map 供前端直接渲染，不再要求前端二次 JSON.parse。</p>
     */
    public record SummaryView(
            Long consultationId,
            String status,
            String failureReason,
            String chiefComplaint,
            String assessmentDigest,
            List<MedicationAction> medicationActions,
            List<LifestyleAction> lifestyleActions,
            String followUp,
            List<String> redFlags,
            Map<String, Object> dataSnapshot,
            String summaryText,
            String aiModel,
            String aiPromptVer,
            LocalDateTime updatedAt) {}

    /** 用药调整条目（对应 consultation_summary.medication_actions_json 的单个元素）。 */
    public record MedicationAction(String action, String drug, String note) {}

    /** 生活方式建议条目（对应 consultation_summary.lifestyle_actions_json 的单个元素）。 */
    public record LifestyleAction(String action, String note) {}
}
