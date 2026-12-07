package com.threadfit.glucopilot.ai.business.kb.index.mq;

import com.threadfit.glucopilot.common.mq.job.JobEnvelope;
import com.threadfit.glucopilot.common.mq.job.JobProperties;
import com.threadfit.glucopilot.common.mq.job.JobPublisher;
import com.threadfit.glucopilot.common.mq.job.JobTypes;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * 索引任务的派发口。
 *
 * <h2>为什么派发失败不让发布接口报错</h2>
 * 任务行已经落在 {@code kb_index_task}（{@code PENDING}），它本身就是待办队列。
 * 投递失败只会让这份文档晚 5 分钟被补扫捡起来，而"发布接口返回 500"会让运营以为发布失败了，
 * 于是再点一次——那才是真正的问题（重复版本、重复任务）。
 *
 * <h2>为什么返回 boolean</h2>
 * 调用方（发布动作 / 手工重建 / 补扫）需要知道"这一刻有没有立刻派出去"：
 * 手工重建的接口可以据此回一句"已排队"/"已提交，稍后自动重试"，而不必去查队列。
 */
@Component
@RequiredArgsConstructor
    /**
     * <p>索引任务的投递口：先落库（插入 {@code PENDING} 任务行），再投 MQ。</p>
     * <p>顺序不能反：先投递后落库，消费端可能在行还不存在时就抢不到任务；
     * 投递失败也不要紧——行已经在了，补扫会在 5 分钟内捡起来。这就是"业务表当 outbox"。</p>
     */
public class KbIndexJobs {

    private static final Logger LOG = LoggerFactory.getLogger(KbIndexJobs.class);

    private final JobPublisher publisher;

    private final JobProperties jobProperties;

    /**
     * @return {@code true} 已交给任务队列；{@code false} 通道关闭或派发失败（等补扫）
     * @param taskId 索引任务 ID（`kb_index_task.id`）
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param trigger 触发方式（`publish` / `manual` / `reconcile`，只进日志与审计）
     */
    public boolean publish(long taskId, Long docId, Integer docVersion, String trigger) {
        if (!jobProperties.isEventDriven()) {
            LOG.debug("任务通道已关闭（event-driven=false），索引任务等补扫 taskId={} docId={}", taskId, docId);
            return false;
        }
        try {
            publisher.publish(JobEnvelope.of(JobTypes.KB_INDEX, taskId, docVersion, null, trigger));
            return true;
        } catch (RuntimeException e) {
            LOG.warn("索引任务派发失败，等补扫重投 taskId={} docId={} version={}",
                    taskId, docId, docVersion, e);
            return false;
        }
    }
}
