package com.threadfit.glucopilot.ai.business.consultsum.service;

import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryInput;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryOutcome;

/**
 * 问诊结果摘要的生成服务：把「问诊单 + 医生报告 + 同期健康数据」压缩成结构化摘要。
 *
 * <p>这是纯 AI 服务——只负责调模型、解析输出，不碰任何数据库。落库交给 {@code ConsultSummaryPort}，
 * 触发交给 MQ。这样它可以像 {@code ContentModerationService} 一样被独立单测，不需要起问诊模块。</p>
 */
public interface ConsultSummaryService {

    /**
     * 生成一份问诊结果摘要。
     *
     * @param input 生成输入（报告正文 + 主题 + 幂等哈希 + 数据快照）
     * @return 解析结果 + 模型编码 + 提示词版本
     * @throws com.threadfit.glucopilot.ai.business.consultsum.support.ConsultSummaryException
     *         报告为空（永久失败）或模型输出不可用（可重试）
     */
    ConsultSummaryOutcome generate(ConsultSummaryInput input);
}
