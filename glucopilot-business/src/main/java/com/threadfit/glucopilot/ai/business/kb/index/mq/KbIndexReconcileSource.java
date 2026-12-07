package com.threadfit.glucopilot.ai.business.kb.index.mq;

import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbIndexTaskMapper;
import com.threadfit.glucopilot.common.mq.job.JobEnvelope;
import com.threadfit.glucopilot.common.mq.job.JobReconcileSource;
import com.threadfit.glucopilot.common.mq.job.JobTypes;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 索引域的补扫源：把「库里还待办、但消息可能没发出去」的任务再派一遍。
 *
 * <h2>为什么知识库比别的域更依赖补扫</h2>
 * 索引任务的触发点很脆：发布动作与消息投递不在同一事务里，而且索引一旦没跑，
 * 现象是「文档显示已发布、但搜不到」——用户不会报错，只会觉得知识库没用。
 * 靠数据库做真相的补扫是唯一能把这类静默缺失捡回来的机制。
 *
 * <h2>为什么这里没有宽限窗口</h2>
 * 别的域要排除「刚提交、正常路径还在路上」的内容，否则会重复投递。
 * 索引域不怕重复：{@code claim} 是条件 UPDATE，第二个消费者直接返回 {@code SKIPPED}，
 * 而代价只是一次 {@code countClaimable} 查询。少一个时间窗口，就少一个与数据库时钟对不齐的地方。
 */
@Component
@RequiredArgsConstructor
// 关闭知识库时保留待办任务，不扫描、不重新投递索引消息。
@ConditionalOnProperty(prefix = "ai.kb", name = "enabled", havingValue = "true")
    /**
     * <p>索引任务的补扫来源：找出"该跑但没跑"的候选，交给 {@code JobReconciler} 每 5 分钟重投一次。</p>
     * <p>三个候选口径：{@code PENDING} 超过 1 分钟（投递丢过）、{@code RUNNING} 租约过期
     * （实例崩溃）、以及"已发布但没有成功任务"的版本（发布后进程被重启）。</p>
     */
public class KbIndexReconcileSource implements JobReconcileSource {

    private final KbIndexTaskMapper taskMapper;

    @Override
    /** {@inheritDoc} */
    public String name() {
        return "kb-index";
    }

    @Override
    /**
     * {@inheritDoc}
     * @param limit 返回条数上限（调用方需保证已夹取到合法区间）
     */
    public List<JobEnvelope> pending(int limit) {
        List<Long> ids = taskMapper.selectReconcileCandidates(limit);
        List<JobEnvelope> jobs = new ArrayList<>(ids.size());
        for (Long id : ids) {
            // revision 留空：管道会自己从任务行读 doc_version，补扫不需要（也不该）替它决定
            jobs.add(JobEnvelope.of(JobTypes.KB_INDEX, id, null, null, "reconcile"));
        }
        return jobs;
    }
}
