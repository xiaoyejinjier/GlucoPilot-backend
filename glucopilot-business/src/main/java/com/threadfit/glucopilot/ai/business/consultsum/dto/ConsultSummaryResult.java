package com.threadfit.glucopilot.ai.business.consultsum.dto;

/**
 * 问诊结果摘要的解析结果：模型输出 JSON 里七个字段的规范化形态。
 *
 * <p>数组字段（用药调整 / 生活方式 / 风险信号）在这里已经序列化成紧凑 JSON 字符串，
 * 直接落 {@code consultation_summary} 的 {@code *_json} 列；字符串字段已按上限截断。</p>
 *
 * @param chiefComplaint        主诉摘要（≤80 字）
 * @param assessmentDigest      医生评估结论摘要（≤200 字）
 * @param medicationActionsJson 本次用药调整（JSON 数组：action/drug/note），无时 '[]'
 * @param lifestyleActionsJson  生活方式建议（JSON 数组：action/note），无时 '[]'
 * @param followUp              复诊与随访安排（≤150 字）
 * @param redFlagsJson          需警惕的信号（JSON 字符串数组），无时 '[]'
 * @param summaryText           面向患者的完整摘要正文（≤300 字），列表/卡片直接展示
 */
public record ConsultSummaryResult(
        String chiefComplaint,
        String assessmentDigest,
        String medicationActionsJson,
        String lifestyleActionsJson,
        String followUp,
        String redFlagsJson,
        String summaryText) {
}
