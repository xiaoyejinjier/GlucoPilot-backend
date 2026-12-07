package com.threadfit.glucopilot.ai.business.kb.index.dto;

import java.time.LocalDateTime;

/**
 * 管理端「索引」页签的一行。
 *
 * <p>刻意不直接返回 {@code KbIndexTask} 实体：实体里有 {@code lease_owner}（主机名+pid）、
 * {@code lease_until}、{@code created_by} 这些运维内部字段，页面用不上，返回出去只是把内部约定
 * 变成外部契约。这里只给"运营需要判断要不要点重试"的字段。</p>
 *
 * @param taskId       {@code kb_index_task.id}
 * @param docVersion   版本号
 * @param taskType     {@code INDEX}（发布触发）/ {@code REINDEX}（手工重建）
 * @param status       {@code PENDING}/{@code RUNNING}/{@code SUCCESS}/{@code FAILED}/{@code CANCELLED}
 * @param attempt      已尝试次数（含当前这次）
 * @param maxAttempt   上限；{@code attempt >= maxAttempt} 且仍为 FAILED 时只能手工重建
 * @param errorCode    失败码（{@code EMBED_RATE_LIMIT} 等），成功时为 null
 * @param errorMsg     失败说明（截断到 500 字，入库时已截）
 * @param startedAt    开始时间
 * @param finishedAt   结束时间；RUNNING 时为 null
 * @param createdAt    创建时间（= 排入队列的时间）
 */
public record KbIndexTaskView(long taskId,
                              long docVersion,
                              String taskType,
                              String status,
                              Integer attempt,
                              Integer maxAttempt,
                              String errorCode,
                              String errorMsg,
                              LocalDateTime startedAt,
                              LocalDateTime finishedAt,
                              LocalDateTime createdAt) {
}
