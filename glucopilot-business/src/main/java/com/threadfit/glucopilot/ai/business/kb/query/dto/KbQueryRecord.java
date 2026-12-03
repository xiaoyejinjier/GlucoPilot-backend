package com.threadfit.glucopilot.ai.business.kb.query.dto;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;

/**
 * 一次检索要落审计的原始信息。
 *
 * <p>只带"工具层才知道的东西"（谁、哪个会话、哪条消息、模型传了什么词）与检索结果本身；
 * 其余字段（原话、命中与否、降级原因、截断）由记录器从 {@link KbRetrieveResult} 与库里推导，
 * 避免调用方各自拼一份、口径慢慢走偏。
 *
 * @param userId    检索发起人；系统触发时可为空
 * @param sessionId 所在会话
 * @param messageId 触发本次检索的用户消息 id（用来回查"用户原话"）
 * @param query     模型实际传入的检索词
 * @param category  检索时指定的类目过滤（可为空）
 * @param result    检索结果（含融合候选、分数、耗时）
 */
public record KbQueryRecord(Long userId,
                            Long sessionId,
                            Long messageId,
                            String query,
                            String category,
                            KbRetrieveResult result) {
}
