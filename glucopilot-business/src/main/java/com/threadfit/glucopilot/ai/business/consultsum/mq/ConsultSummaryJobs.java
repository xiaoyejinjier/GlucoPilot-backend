package com.threadfit.glucopilot.ai.business.consultsum.mq;

import com.threadfit.glucopilot.common.mq.job.JobEnvelope;
import com.threadfit.glucopilot.common.mq.job.JobProperties;
import com.threadfit.glucopilot.common.mq.job.JobPublisher;
import com.threadfit.glucopilot.common.mq.job.JobTypes;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * 问诊结果摘要任务的派发口。
 *
 * <h2>为什么派发失败不让调用方报错</h2>
 * {@code consultation_summary} 里的 PENDING 行本身就是待办队列：投递失败只会让这份摘要
 * 晚一点被「患者打开详情时的兜底补投」捡起来，而「医生提交报告返回 500」会让医生以为报告没出，
 * 于是再点一次——那才是真正的问题。
 *
 * <h2>为什么返回 boolean</h2>
 * 调用方需要知道「这一刻有没有立刻派出去」：详情兜底可以据此决定要不要再补一次，而不必去查队列。
 */
@Component
@RequiredArgsConstructor
public class ConsultSummaryJobs {

    private static final Logger LOG = LoggerFactory.getLogger(ConsultSummaryJobs.class);

    private final JobPublisher publisher;

    private final JobProperties jobProperties;

    /**
     * 把一次问诊结果摘要生成投进 MQ。
     *
     * @param consultationId 问诊 ID（{@code consultation_request.id}，即信封的 refId）
     * @param trigger        触发方式（{@code report} / {@code fallback}，只进日志与审计）
     * @return {@code true} 已交给队列；{@code false} 通道关闭或派发失败（等兜底）
     */
    public boolean publish(long consultationId, String trigger) {
        if (!jobProperties.isEventDriven()) {
            LOG.debug("任务通道已关闭（event-driven=false），问诊摘要等兜底 consultationId={}", consultationId);
            return false;
        }
        try {
            publisher.publish(JobEnvelope.of(JobTypes.CONSULT_SUMMARY, consultationId, null, null, trigger));
            return true;
        } catch (RuntimeException e) {
            LOG.warn("问诊摘要任务派发失败，等兜底重投 consultationId={}", consultationId, e);
            return false;
        }
    }
}
