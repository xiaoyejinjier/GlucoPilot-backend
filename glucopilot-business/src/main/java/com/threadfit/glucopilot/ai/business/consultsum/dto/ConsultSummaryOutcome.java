package com.threadfit.glucopilot.ai.business.consultsum.dto;

/**
 * 一次摘要生成的全部产物：解析结果 + 溯源信息。
 *
 * <p>模型编码与提示词版本必须随结果一起返回并落库——否则事后回答不了
 * 「这条摘要当时是用哪个模型、哪版提示词生成的」，成本核算与排障会得出相反结论。</p>
 *
 * @param result        解析后的摘要字段
 * @param modelCode     真实被调用的模型编码（取自响应元数据，空串表示未取到）
 * @param promptVersion 提示词版本标签（如 consult-summary@v1）
 */
public record ConsultSummaryOutcome(
        ConsultSummaryResult result,
        String modelCode,
        String promptVersion) {
}
