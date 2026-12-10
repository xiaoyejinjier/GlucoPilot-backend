package com.threadfit.glucopilot.ai.business.consultsum.mq;

import com.threadfit.glucopilot.ai.business.consultsum.ConsultSummaryPort;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryInput;
import com.threadfit.glucopilot.ai.business.consultsum.dto.ConsultSummaryOutcome;
import com.threadfit.glucopilot.ai.business.consultsum.service.ConsultSummaryService;
import com.threadfit.glucopilot.ai.business.consultsum.support.ConsultSummaryException;
import com.threadfit.glucopilot.common.mq.job.JobEnvelope;
import com.threadfit.glucopilot.common.mq.job.JobHandler;
import com.threadfit.glucopilot.common.mq.job.JobOutcome;
import com.threadfit.glucopilot.common.mq.job.JobTypes;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * 问诊结果摘要任务处理器：把 {@code CONSULT_SUMMARY} 消息接到生成链路上。
 *
 * <h2>{@code claim} 为什么只查状态</h2>
 * 真正的并发保护在 {@code markReady / markFailed} 的 {@code WHERE status='PENDING'} 条件更新里。
 * 这里的 {@code isPending} 是为了让重复投递在<b>调模型之前</b>就返回：一次生成要 60 秒 + 一次模型调用，
 * 白跑很贵。已 READY / FAILED 的直接 ack 跳过。
 *
 * <h2>三态的映射</h2>
 * <ul>
 *   <li>生成成功 → {@code markReady} → {@code SUCCESS}；</li>
 *   <li>报告为空（{@link ConsultSummaryException#isPermanent()}）→ {@code markFailed} → {@code PERMANENT}；</li>
 *   <li>模型超时 / 输出不可解析 → {@code markFailed}（可重试）→ {@code RETRYABLE}，死信重投再试；</li>
 *   <li>其它未知异常 → 不动状态、返回 {@code RETRYABLE}（保持 PENDING 等重投）。</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class ConsultSummaryJobHandler implements JobHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ConsultSummaryJobHandler.class);

    private final ConsultSummaryPort port;

    private final ConsultSummaryService service;

    @Override
    public String type() {
        return JobTypes.CONSULT_SUMMARY;
    }

    @Override
    public boolean claim(JobEnvelope envelope) {
        Long consultationId = envelope.refId();
        if (consultationId == null) {
            return false;
        }
        return port.isPending(consultationId);
    }

    @Override
    public JobOutcome handle(JobEnvelope envelope) {
        long consultationId = envelope.refId();
        ConsultSummaryInput input = port.load(consultationId);
        if (input == null) {
            port.markFailed(consultationId, "问诊或医生报告不存在");
            LOG.warn("问诊摘要生成跳过：问诊或报告不存在 consultationId={}", consultationId);
            return JobOutcome.PERMANENT;
        }
        ConsultSummaryOutcome outcome;
        try {
            outcome = service.generate(input);
        } catch (ConsultSummaryException ex) {
            port.markFailed(consultationId, ex.getMessage());
            LOG.warn("问诊摘要生成失败 consultationId={} permanent={} msg={}",
                    consultationId, ex.isPermanent(), ex.getMessage());
            return ex.isPermanent() ? JobOutcome.PERMANENT : JobOutcome.RETRYABLE;
        } catch (RuntimeException ex) {
            // 未知异常更像是环境问题，保持 PENDING 等重投，不落 FAILED
            LOG.warn("问诊摘要生成未知异常 consultationId={}", consultationId, ex);
            return JobOutcome.RETRYABLE;
        }
        port.markReady(consultationId, outcome.result(), outcome.modelCode(), outcome.promptVersion(),
                input.dataSnapshotJson());
        LOG.info("问诊摘要已生成 consultationId={} 模型={} 提示词={}",
                consultationId, outcome.modelCode(), outcome.promptVersion());
        return JobOutcome.SUCCESS;
    }
}
