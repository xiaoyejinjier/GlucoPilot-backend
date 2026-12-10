package com.threadfit.glucopilot.ai.business.consultsum.dto;

/**
 * 问诊结果摘要的生成输入：由 {@code ConsultSummaryPort.load} 从问诊与医生报告里组装，
 * 喂给 {@code ConsultSummaryService} 做一次模型调用。
 *
 * <p>这里不存任何业务表对象，只带「模型要读的文本」和「幂等/溯源要用的标识」，
 * 让 ai 包永远不需要 import 问诊模块。</p>
 *
 * @param consultationId   问诊 ID（{@code consultation_request.id}），落库与溯源都用它
 * @param topic            问诊主题的展示名（如「血糖偏高咨询」），没有时退回主题编码
 * @param reportText       带标签拼接好的医生报告正文（评估 / 用药 / 随访），是模型读的原始材料
 * @param reportHash       报告原文的 SHA-256，判断「报告变了要不要重生成」，也参与幂等
 * @param dataSnapshotJson 同期健康数据快照（JSON 字符串），由生成链路写入而非模型输出；无数据时 '{}'
 */
public record ConsultSummaryInput(
        long consultationId,
        String topic,
        String reportText,
        String reportHash,
        String dataSnapshotJson) {
}
