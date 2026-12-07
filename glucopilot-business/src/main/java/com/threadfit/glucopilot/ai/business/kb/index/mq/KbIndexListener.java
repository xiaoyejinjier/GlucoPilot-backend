package com.threadfit.glucopilot.ai.business.kb.index.mq;

import com.threadfit.glucopilot.common.mq.job.JobListener;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import com.rabbitmq.client.Channel;

import lombok.RequiredArgsConstructor;

/**
 * 知识库索引队列的消费入口。
 *
 * <p>并发默认 2：一份文档的索引会同时吃 CPU（PDF 解析）、内存（原文 + 块）与 embedding 配额。
 * 再高，单份文档反而更慢（互相抢 CPU），也更容易撞厂商限流。</p>
 *
 * <p>只有知识库与任务通道都开启时才消费。知识库关闭时管道、处理器也不会创建，
 * 不启动消费者可避免将其他实例投递的索引消息当成未知任务送入死信；队列待办保留到启用后处理。</p>
 */
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${ai.kb.enabled:false} and ${glucopilot.mq.jobs.enabled:true}")
    /**
     * <p>{@code glucopilot.job.kb} 队列的消费者：把原始消息交给统一的分派器，不在这里写业务。</p>
     * <p>ack/nack 语义由 {@code JobListener} 统一决定（RETRYABLE 走 nack 进死信、其余 ack），
     * 分两个类是为了让"所有任务域同一套失败语义"这件事不被各域自行改写。</p>
     */
public class KbIndexListener {

    private final JobListener jobListener;

    @RabbitListener(
            queues = "${glucopilot.mq.jobs.kb-queue:glucopilot.job.kb}",
            containerFactory = "jobContainerFactory",
            concurrency = "${glucopilot.mq.jobs.kb-concurrency:2}")
    /**
     * 接收一条消息并转交分派器。
     * @param message 原始 AMQP 消息（负载是 {@code JobEnvelope} 的 JSON）
     * @param channel 当前信道，由分派器据此 ack/nack
     * @param message 消息对象（AMQP 消息或对话消息，按方法说明）
     * @param channel AI 通道（text / vision / embed）
     */
    public void onMessage(Message message, Channel channel) throws java.io.IOException {
        jobListener.handle(message, channel);
    }
}
