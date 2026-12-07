package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbIndexTask;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 索引任务的状态机（{@code kb_index_task}）。
 *
 * <h2>为什么所有状态推进都是条件 UPDATE</h2>
 * 消息至少投递一次：补扫与 MQ 会重叠、死信会重投、运维会手工重试。所以"这条任务归谁"只能由
 * {@code WHERE status = ...} 的行数回答，而不是由"我读过它、它当时还是 PENDING"回答。
 * 本接口每个写方法都返回 {@code int}（影响行数），0 就是"别人抢走了/已经办完"，是正常路径。
 *
 * <h2>为什么僵尸回收藏在 {@link #claim} 里</h2>
 * 消费者崩溃时任务停在 {@code RUNNING} 且 {@code lease_until} 会过期。若另写一个定时器扫，
 * 就要处理"扫的时候另一台刚续了租约"的竞态；把它写进 claim 的条件
 * （{@code status='PENDING' OR lease 已过期}）之后，回收与领取是同一个原子动作，
 * 谁先执行谁拿到，不存在"回收把活人的任务抢走"。
 */
@Mapper
    /**
     * <p>{@code kb_index_task} 的数据访问：领取（含僵尸回收）、补扫候选、成功/失败/退回/取消。</p>
     * <p>领取是条件 UPDATE（{@code status='PENDING'} 或租约过期），靠影响行数保证单机/多机都只有一个执行者；
     * {@code requeueOrFail} 里 status 的 CASE 必须写在 {@code attempt = attempt + 1} 之前，
     * 顺序反了会把这次尝试算两次。</p>
     */
public interface KbIndexTaskMapper extends BaseMapper<KbIndexTask> {

    /**
     * 数据库时钟。
     *
     * <p>租约过期的判据必须与写 {@code lease_until} 的是同一个时钟：JVM +08 与 MySQL 会话 UTC
     * 差 8 小时时，会把刚领到的任务立刻判成超时（这个坑在审核与 OCR 上各踩过一次）。
     */
    @Select("SELECT CURRENT_TIMESTAMP")
    LocalDateTime selectDbNow();

    /**
     * 认领任务（含僵尸回收）：{@code PENDING} 或「{@code RUNNING} 且租约已过期」都可被领取。
     *
     * @return 1 表示本次归我；0 表示别人在跑或已经办完
     */
    @Update("UPDATE kb_index_task SET status = 'RUNNING', lease_owner = #{owner}, lease_until = #{leaseUntil}, "
            + "started_at = CURRENT_TIMESTAMP(3), error_code = NULL, error_msg = NULL, finished_at = NULL "
            + "WHERE id = #{id} AND (status = 'PENDING' "
            + "  OR (status = 'RUNNING' AND (lease_until IS NULL OR lease_until < CURRENT_TIMESTAMP(3))))")
    int claim(@Param("id") long id, @Param("owner") String owner, @Param("leaseUntil") LocalDateTime leaseUntil);

    /** 是否值得进入管道（处理器 {@code claim} 的预检）：只读，不产生副作用。 */
    @Select("SELECT COUNT(*) FROM kb_index_task WHERE id = #{id} AND (status = 'PENDING' "
            + "  OR (status = 'RUNNING' AND (lease_until IS NULL OR lease_until < CURRENT_TIMESTAMP(3))))")
    int countClaimable(@Param("id") long id);

    /** 补扫：待办 + 卡住的 RUNNING，按创建顺序。 */
    @Select("SELECT id FROM kb_index_task WHERE status = 'PENDING' "
            + "  OR (status = 'RUNNING' AND lease_until < CURRENT_TIMESTAMP(3)) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<Long> selectReconcileCandidates(@Param("limit") int limit);

    /** 成功：清掉上一次的错误痕迹（同一行会被重试复用）。 */
    @Update("UPDATE kb_index_task SET status = 'SUCCESS', finished_at = CURRENT_TIMESTAMP(3), "
            + "error_code = NULL, error_msg = NULL, lease_owner = NULL, lease_until = NULL WHERE id = #{id}")
    int finishSuccess(@Param("id") long id);

    /** 终态失败：不再重投，等人工处置（后台可见、可点重试）。 */
    @Update("UPDATE kb_index_task SET status = 'FAILED', error_code = #{errorCode}, error_msg = #{errorMsg}, "
            + "finished_at = CURRENT_TIMESTAMP(3), lease_owner = NULL, lease_until = NULL WHERE id = #{id}")
    int finishFailed(@Param("id") long id, @Param("errorCode") String errorCode, @Param("errorMsg") String errorMsg);

    /**
     * 可重试失败：{@code attempt+1}，未超上限回 {@code PENDING}，超了落 {@code FAILED}。
     *
     * <p>注意 SET 的顺序：{@code status} 的 CASE 必须写在 {@code attempt = attempt + 1} **之前**——
     * MySQL 的赋值是从左到右生效的，反过来的话 CASE 里读到的是已经加过一次的值，等于多算一次。
     */
    @Update("UPDATE kb_index_task SET "
            + "status = CASE WHEN attempt + 1 >= max_attempt THEN 'FAILED' ELSE 'PENDING' END, "
            + "finished_at = CASE WHEN attempt + 1 >= max_attempt THEN CURRENT_TIMESTAMP(3) ELSE NULL END, "
            + "attempt = attempt + 1, error_code = #{errorCode}, error_msg = #{errorMsg}, "
            + "lease_owner = NULL, lease_until = NULL WHERE id = #{id}")
    int requeueOrFail(@Param("id") long id,
                      @Param("errorCode") String errorCode,
                      @Param("errorMsg") String errorMsg);

    /** 取消（不是失败）：版本变了/下架了，重试没有意义，也不该计入失败率。 */
    @Update("UPDATE kb_index_task SET status = 'CANCELLED', error_code = #{errorCode}, error_msg = #{errorMsg}, "
            + "finished_at = CURRENT_TIMESTAMP(3), lease_owner = NULL, lease_until = NULL WHERE id = #{id}")
    int cancel(@Param("id") long id, @Param("errorCode") String errorCode, @Param("errorMsg") String errorMsg);

    /**
     * 某篇文档的任务历史（新的在前），供管理端「索引」页签展示。
     *
     * <p>刻意按 {@code doc_id} 而不是按状态查：运营关心的是"这篇文档上次为什么没进去"，
     * 而不是"全库有多少失败任务"——后者会把人引向批量重试，而那正是设计里不鼓励的动作。</p>
     */
    @Select("SELECT id, doc_id AS docId, doc_version AS docVersion, parsed_revision AS parsedRevision, "
            + "task_type AS taskType, status, attempt, max_attempt AS maxAttempt, "
            + "error_code AS errorCode, error_msg AS errorMsg, started_at AS startedAt, "
            + "finished_at AS finishedAt, gmt_create AS gmtCreate "
            + "FROM kb_index_task WHERE doc_id = #{docId} ORDER BY id DESC LIMIT #{limit}")
    List<KbIndexTask> selectByDoc(@Param("docId") Long docId, @Param("limit") int limit);

    /**
     * 清理终态任务行（保留策略：{@code SUCCESS}/{@code CANCELLED} 存 30 天）。
     *
     * <p>为什么不带 {@code LIMIT}：MySQL 的 {@code DELETE ... LIMIT} 在 H2（单测）里不支持，
     * 而这张表的行数是"每篇文档每次发布/重建一行"，量级在千级，一次全删比批量循环简单且可重入。
     * {@code FAILED} 与 {@code PENDING} 永不删——前者是排查依据，后者还在队列里。</p>
     */
    @Delete("DELETE FROM kb_index_task WHERE status IN ('SUCCESS', 'CANCELLED') AND finished_at < #{before}")
    int purgeFinishedBefore(@Param("before") LocalDateTime before);
}
