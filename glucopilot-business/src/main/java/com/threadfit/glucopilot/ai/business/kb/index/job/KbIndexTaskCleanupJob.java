package com.threadfit.glucopilot.ai.business.kb.index.job;

import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbIndexTaskMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

import lombok.RequiredArgsConstructor;

/**
 * 索引任务行的保留策略：{@code SUCCESS}/{@code CANCELLED} 存 30 天后删除。
 *
 * <h2>为什么单独一个任务，而不是塞进 {@code AiCallLogCleanupJob}</h2>
 * 那个类在 {@code ai.model.job} 包，负责模型调用账本；索引任务属于 {@code ai.business.kb}。
 * 塞进去会让 kb 表的清理逻辑依赖 model 包的调度类，将来把 kb 拆成独立部署时又多一处要改。
 *
 * <h2>为什么只删终态、且只删成功与取消</h2>
 * <ul>
 *   <li>{@code FAILED}：运营排查"上次为什么失败"的唯一依据，删了就再也答不出；</li>
 *   <li>{@code PENDING}/{@code RUNNING}：还在队列里；</li>
 *   <li>{@code CANCELLED}：版本已下架/改版，重试没有意义，留 30 天足够回溯（且不计入失败率）。</li>
 * </ul>
 *
 * <h2>为什么是 3:40</h2>
 * 和 {@code AiCallLogCleanupJob}（3:30）错开 10 分钟，避免两个批量删除在同一秒抢行锁。
 */
@Component
@RequiredArgsConstructor
    /**
     * <p>索引任务的保留清理：每天凌晨删掉 30 天前"已终结"的任务行。</p>
     * <p>只删 {@code SUCCESS} 与 {@code CANCELLED}：{@code FAILED} 是人工排查的依据，
     * {@code PENDING}/{@code RUNNING} 还在流程里，删掉会让补扫失去线索。</p>
     */
public class KbIndexTaskCleanupJob {

    private static final Logger LOG = LoggerFactory.getLogger(KbIndexTaskCleanupJob.class);

    /** 终态任务保留天数。改小会让"上个月那次失败"消失，改大只是多几行数据。 */
    static final int RETENTION_DAYS = 30;

    private final KbIndexTaskMapper taskMapper;

    @Scheduled(cron = "0 40 3 * * *")
    /**
     * 执行一次清理（{@code cron = 0 40 3 * * *}）。删除按批进行，避免一次锁太多行。
     */
    public void cleanup() {
        LocalDateTime before = LocalDateTime.now().minusDays(RETENTION_DAYS);
        try {
            int deleted = taskMapper.purgeFinishedBefore(before);
            if (deleted > 0) {
                LOG.info("索引任务清理：删除 {} 条超过 {} 天的终态任务（cutoff={}）", deleted, RETENTION_DAYS, before);
            }
        } catch (RuntimeException e) {
            // 清理失败不影响任何业务动作：任务行多留一天而已，下次再删。
            LOG.warn("索引任务清理失败，下次调度重试 cutoff={}", before, e);
        }
    }
}
