package com.threadfit.glucopilot.consultation.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 问诊结果 AI 摘要（病例分析）：医生提交报告后，由 AI 场景 CONSULT_SUMMARY 异步生成的
 * 结构化摘要。一个问诊（consultation_id）最多一条，幂等靠 doctor_report_hash。
 * <p>
 * 列名走全局 map-underscore-to-camel-case，所以这里用驼峰字段名对应 consultation_summary
 * 的蛇形列（如 medicationActionsJson ↔ medication_actions_json）。
 */
@Data
public class ConsultationSummary {

    /** 主键。 */
    private Long id;

    /** 所属问诊（consultation_request.id），uk_consultation_summary 唯一。 */
    private Long consultationId;

    /** 生成时所读医生报告的 SHA-256，用于判断「报告是否变了、要不要重生成」。 */
    private String doctorReportHash;

    /** 生成状态：PENDING（待生成/生成中）、READY（成功）、FAILED（失败，见 failureReason）。 */
    private String status;

    /** 主诉摘要（模型输出，≤80 字）。 */
    private String chiefComplaint;

    /** 医生评估结论摘要（模型输出，≤200 字）。 */
    private String assessmentDigest;

    /** 本次用药调整（JSON 数组字符串：action/drug/note），无调整时 '[]'。 */
    private String medicationActionsJson;

    /** 生活方式建议（JSON 数组字符串：action/note），无建议时 '[]'。 */
    private String lifestyleActionsJson;

    /** 复诊与随访安排（模型输出，≤150 字）。 */
    private String followUp;

    /** 需要警惕的信号（JSON 数组字符串），无时 '[]'。 */
    private String redFlagsJson;

    /** 生成时所聚合的同期健康数据快照（由生成链路写入，非模型输出），'{}' 表示无。 */
    private String dataSnapshotJson;

    /** 面向患者的完整摘要正文（模型输出，≤300 字），供列表/卡片直接展示。 */
    private String summaryText;

    /** 生成所用的模型编码（回填，便于溯源）。 */
    private String aiModel;

    /** 生成所用的提示词版本标签（如 consult-summary@v1），便于回答「当时用哪版提示词总结的」。 */
    private String aiPromptVer;

    /** 失败原因（status=FAILED 时非空）。 */
    private String failureReason;

    /** 乐观锁版本，每次状态/内容写入 +1。 */
    private Long version;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
