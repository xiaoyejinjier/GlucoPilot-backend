package com.threadfit.glucopilot.ai.business.chat.service;

import com.threadfit.glucopilot.ai.business.chat.dto.ChatContextShard;

import java.util.List;

/**
 * 「这一轮注入了哪些知识库片段」的查询口（chat 侧声明的端口，kb 侧实现）。
 *
 * <h2>为什么是端口而不是直接依赖</h2>
 * 分片落库在 chat 的收尾链路上，而知识库在 {@code ai.business.kb} 包里。让 chat 直接依赖 kb，
 * 会把两个互不相干的业务绑在一起（chat 单测也得多准备一张 kb 表）。这里照
 * {@code ModerationHitAuditQuery} 的先例：<b>消费方声明接口，提供方出实现</b>，
 * 依赖方向是 kb → chat，与"知识库可以被对话能力调用"这件事一致。
 *
 * <h2>为什么不是工具自己写分片</h2>
 * 工具执行时拿不到 {@code assistant_msg_id}（那时助手消息还没插库），而 {@code chat_context}
 * 每一行都要挂在这条消息上。所以只能在收尾阶段回查——按"触发本次检索的用户消息 id"取。
 *
 * <h2>实现约束</h2>
 * 只返回<b>元数据</b>：一次检索一片，token 是这次注入的估算之和；不返回正文、不返回标题。
 * 查不到就返回空列表，<b>不要抛异常</b>——观测缺一片不该让一轮回复失败。
 */
public interface KbPassageShardSource {

    /**
     * 取某一轮注入的知识库片段。
     *
     * @param userId       当前用户（kb_query_log 按用户+消息双条件定位，防串号）
     * @param triggerMsgId 本轮触发的用户消息 id（{@code kb_query_log.message_id}）
     * @return 分片列表，可能为空；实现内部失败返回空而不是抛
     */
    List<ChatContextShard> shardsFor(Long userId, Long triggerMsgId);
}
