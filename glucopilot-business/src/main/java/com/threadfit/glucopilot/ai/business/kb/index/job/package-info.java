/**
 * 索引任务行的保留调度。
 *
 * <p>{@link com.threadfit.glucopilot.ai.business.kb.index.job.KbIndexTaskCleanupJob} 每天凌晨删一次
 * 超过 30 天的成功/取消任务；失败任务永不删除（排查依据）。</p>
 */
package com.threadfit.glucopilot.ai.business.kb.index.job;
