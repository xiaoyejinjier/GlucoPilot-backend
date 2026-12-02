package com.threadfit.glucopilot.ai.business.kb.index.mq;

import com.threadfit.glucopilot.common.mq.job.JobListener;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.rabbitmq.client.Channel;

import lombok.RequiredArgsConstructor;

/**
 * 知识库索引队列的消费入口。
 *
 * <p>并发默认 2：一份文档的索引会同时吃 CPU（PDF 解析）、内存（原文 + 块）与 embedding 配额。
 * 再高，单份文档反而更慢（互相抢 CPU），也更容易撞厂商限流。</p>
 *
 * <p>注意这里没有 {@code ai.kb.enabled} 条件：队列与消费者是基础设施，知识库关闭时
 * 队列里本来就不会有消息；给消费者加条件只会在开关切换时留下"消息没人收"的坑。
 * 真正的开关在 {@code KbVectorStore} 与管道 Bean 上。</p>
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "glucopilot.mq.jobs", name = "enabled", havingValue = "true", matchIfMissing = true)
public class KbIndexListener {

    private final JobListener jobListener;

    @RabbitListener(
            queues = "${glucopilot.mq.jobs.kb-queue:glucopilot.job.kb}",
            containerFactory = "jobContainerFactory",
            concurrency = "${glucopilot.mq.jobs.kb-concurrency:2}")
    public void onMessage(Message message, Channel channel) throws java.io.IOException {
        jobListener.handle(message, channel);
    }
}
