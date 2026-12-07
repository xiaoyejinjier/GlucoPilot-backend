package com.threadfit.glucopilot.ai.business.kb.query.service.impl;

import com.threadfit.glucopilot.ai.business.chat.dto.ChatContextShard;
import com.threadfit.glucopilot.ai.business.chat.service.KbPassageShardSource;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbQueryLogMapper;
import com.threadfit.glucopilot.ai.business.kb.query.dto.KbPassageShardRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 把 {@code kb_query_log} 里的检索记录翻译成 {@code chat_context} 的 kb_passage 分片。
 *
 * <h2>为什么按「一次检索」分片</h2>
 * 一次检索注入 3 段正文，拆成 3 片只会让「上下文构成」多出三条细条；想知道的是
 * 「这一轮为了查资料多花了多少 token」。逐块明细在 {@code kb_query_log.selected_ids}，
 * 那里才是查证据的地方（T4 的 {@code get_kb_evidence} 也按它校验越权）。
 *
 * <h2>为什么失败只 WARN</h2>
 * 与 {@code ChatContextRecorderImpl} 同一条纪律：分片是旁路观测，写不进去不能否决这一轮回复。
 * 这里连异常都不往外抛——端口契约就是"查不到给空列表"。
 *
 * <h2>为什么 null 当 0</h2>
 * V121 之前的历史行没有 {@code injected_tokens}。把 null 当 0 会让「旧数据」看起来像
 * 「注入了 0 token」，但另一条路（跳过这一行）会让分片总数与实际注入次数对不上。
 * 选择前者：分片条数忠实于事实，token 只是估算，缺失时按 0 记并在日志里 debug 一次。
 */
@Slf4j
@Service
@RequiredArgsConstructor
    /**
     * <p>把"本轮注入了哪些知识库片段"翻译成 {@code chat_context} 分片。</p>
     * <p>按 {@code user_id + message_id} 双条件回查，而不是只用 message_id：
     * 消息主键虽然全局唯一，但审计类查询带上 user_id 可以挡住"拿别人的 messageId 反查"；
     * 回查失败只告警、不出分片，因为分片是观测数据、不能影响对话本身。</p>
     */
public class KbPassageShardSourceImpl implements KbPassageShardSource {

    /**
     * 一轮最多回填几片。
     *
     * <p>正常一轮只有 1 次检索（重复调用被 {@code ToolRepeatGuard} 挡在 30 分钟内），
     * 这个上限只防"某条链路把工具循环放开了"时把 chat_context 写爆。
     */
    private static final int MAX_SHARDS_PER_ROUND = 4;

    private final KbQueryLogMapper queryLogMapper;

    @Override
    /**
     * {@inheritDoc}
     * @param userId 用户 ID（`user_account.id`）
     * @param triggerMsgId 触发本轮的那条用户消息 ID（`chat_message.id`）
     */
    public List<ChatContextShard> shardsFor(Long userId, Long triggerMsgId) {
        if (userId == null || triggerMsgId == null) {
            return List.of();
        }
        try {
            List<KbPassageShardRow> rows = queryLogMapper.selectPassageShards(userId, triggerMsgId, MAX_SHARDS_PER_ROUND);
            if (rows == null || rows.isEmpty()) {
                return List.of();
            }
            List<ChatContextShard> shards = new ArrayList<>(rows.size());
            for (KbPassageShardRow row : rows) {
                if (row == null || row.getId() == null) {
                    continue;
                }
                Integer tokens = row.getInjectedTokens();
                if (tokens == null) {
                    log.debug("知识库检索记录缺注入 token（V121 之前的历史行）queryLogId={}", row.getId());
                }
                shards.add(ChatContextShard.kbPassage(String.valueOf(row.getId()), tokens == null ? 0 : tokens));
            }
            return shards;
        } catch (RuntimeException e) {
            log.warn("回填知识库片段分片失败（不影响本轮回复）userId={} msgId={} 原因={}",
                    userId, triggerMsgId, e.getMessage());
            return List.of();
        }
    }
}
