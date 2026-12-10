package com.threadfit.glucopilot.ai.business.consultsum.mq;

import com.rabbitmq.client.Channel;
import com.threadfit.glucopilot.common.mq.job.JobListener;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import java.io.IOException;

/**
 * 问诊结果摘要队列的消费入口。
 *
 * <p>并发默认 2：单条摘要要调一次模型（60 秒超时），2 路足够覆盖「医生出报告后几十秒内出摘要」，
 * 又不会在故障重投时瞬间打满模型侧限流。</p>
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        prefix = "glucopilot.mq.jobs",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class ConsultSummaryListener {

    private final JobListener listener;

    @RabbitListener(
            queues = "${glucopilot.mq.jobs.consult-summary-queue:glucopilot.job.consult-summary}",
            containerFactory = "jobContainerFactory",
            concurrency = "${glucopilot.mq.jobs.consult-summary-concurrency:2}")
    public void onMessage(Message message, Channel channel) throws IOException {
        listener.handle(message, channel);
    }
}
