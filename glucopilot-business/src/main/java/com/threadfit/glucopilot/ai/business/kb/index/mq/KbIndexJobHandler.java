package com.threadfit.glucopilot.ai.business.kb.index.mq;

import com.threadfit.glucopilot.ai.business.kb.index.dto.KbIndexResult;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbIndexTaskMapper;
import com.threadfit.glucopilot.ai.business.kb.index.service.KbIndexPipelineService;
import com.threadfit.glucopilot.common.mq.job.JobEnvelope;
import com.threadfit.glucopilot.common.mq.job.JobHandler;
import com.threadfit.glucopilot.common.mq.job.JobOutcome;
import com.threadfit.glucopilot.common.mq.job.JobTypes;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * 知识库索引任务处理器：把 {@code KB_INDEX} 消息接到管道上。
 *
 * <h2>为什么 {@code claim} 只查一次状态</h2>
 * 真正的竞争用 {@code KbIndexTaskMapper.claim} 的条件更新解决（那一步才是原子的）。
 * 这里的 {@code countClaimable} 是为了让"重复投递"在<b>开始解析之前</b>就返回：
 * 一份大 PDF 的解析 + 向量化可能几分钟、几十次 embedding 调用，白跑一次很贵。
 *
 * <h2>为什么失败要如实返回 {@code RETRYABLE}，不像记忆抽取那样一律 SUCCESS</h2>
 * 记忆抽取失败归零无所谓（下次会话结束再抽），而知识库索引失败意味着<b>这份文档检索不到</b>：
 * 限流、超时、PG 抖动都应该让死信重投真的再试一次；格式不支持之类的则由管道标成
 * {@code PERMANENT}，ack 掉、状态留 FAILED 等人工换文件。这个区分由
 * {@link KbIndexResult#outcome()} 统一给出，这里不重复判断。
 */
@Component
@ConditionalOnProperty(prefix = "ai.kb", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "ai.kb", name = "enabled", havingValue = "true")
    /**
     * <p>{@code KB_INDEX} 类型任务的处理器：把 MQ 消息翻译成一次管道执行，并把结果映射成
     * {@code JobOutcome}（SUCCESS/RETRYABLE/PERMANENT）。</p>
     * <p>{@code claim} 用任务的 {@code task_id} 做条件领取：同一条消息重投时只有第一次能抢到，
     * 第二次直接 {@code SUCCESS} 跳过，这是幂等的来源。</p>
     */
public class KbIndexJobHandler implements JobHandler {

    private static final Logger LOG = LoggerFactory.getLogger(KbIndexJobHandler.class);

    private final KbIndexTaskMapper taskMapper;

    private final KbIndexPipelineService pipeline;

    @Override
    /** {@inheritDoc} */
    public String type() {
        return JobTypes.KB_INDEX;
    }

    @Override
    /**
     * {@inheritDoc}
     * @param envelope 任务信封（含 jobId / type / refId / revision / attempt）
     */
    public boolean claim(JobEnvelope envelope) {
        Long taskId = envelope.refId();
        if (taskId == null) {
            return false;
        }
        return taskMapper.countClaimable(taskId) > 0;
    }

    @Override
    /**
     * {@inheritDoc}
     * @param envelope 任务信封（含 jobId / type / refId / revision / attempt）
     */
    public JobOutcome handle(JobEnvelope envelope) {
        KbIndexResult result = pipeline.run(envelope.refId(), "event");
        LOG.info("知识库索引任务收尾 taskId={} status={} 块={} 就绪={} outcome={} msg={}",
                envelope.refId(), result.status(), result.chunkCount(), result.readyCount(),
                result.outcome(), result.message());
        return result.outcome();
    }
}
