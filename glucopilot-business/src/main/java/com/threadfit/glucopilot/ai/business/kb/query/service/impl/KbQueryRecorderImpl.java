package com.threadfit.glucopilot.ai.business.kb.query.service.impl;

import com.threadfit.glucopilot.ai.business.chat.entity.ChatMessage;
import com.threadfit.glucopilot.ai.business.chat.mapper.ChatMessageMapper;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbQueryLog;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbQueryLogMapper;
import com.threadfit.glucopilot.ai.business.kb.chunk.support.ChunkTokens;
import com.threadfit.glucopilot.ai.business.kb.query.dto.KbQueryRecord;
import com.threadfit.glucopilot.ai.business.kb.query.service.KbQueryRecorder;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.common.util.JsonUtils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link KbQueryRecorder} 的落库实现。
 *
 * <h2>几个字段的取值口径</h2>
 * <ul>
 *   <li><b>{@code rawQuery}</b>：按 {@code messageId} 回查 {@code chat_message.content_text}。
 *       回查不到（消息被删、系统触发）就退回检索词——宁可把"模型改写过"记成原话，
 *       也不要让这一列空着，否则统计"用户问了什么"时会凭空少一批。</li>
 *   <li><b>{@code rewrittenQuery}</b>：与 {@code rawQuery} 相同就留空。
 *       "留空"本身是一条信息：模型没有改写。</li>
 *   <li><b>{@code degraded}</b>：三态。向量通道挂了记 {@code VECTOR_DOWN}（这时候命中少是通道问题，
 *       不是内容缺失）；通道正常但两路都空记 {@code EMPTY}（这才是"知识库真没收录"）；
 *       正常命中留空。</li>
 *   <li><b>{@code threshold}</b>：<b>恒不写</b>。现在没有阈值，RRF 分跨查询不可比，
 *       填一个数字等于事后编一个解释。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
    /**
     * <p>检索审计的写入器：每次检索落一行 {@code kb_query_log}，并记录最终注入的 token 数。</p>
     * <p>失败只 WARN 不抛：审计是旁路，不能因为写日志失败让用户问不了问题。</p>
     */
public class KbQueryRecorderImpl implements KbQueryRecorder {

    /** {@code raw_query} 列宽 500，超了由这里截，别让 insert 报 Data too long。 */
    private static final int MAX_QUERY_CHARS = 500;

    static final String DEGRADED_VECTOR_DOWN = "VECTOR_DOWN";

    static final String DEGRADED_EMPTY = "EMPTY";

    private final KbQueryLogMapper queryLogMapper;

    private final ChatMessageMapper chatMessageMapper;

    private final JsonUtils jsonUtils;

    @Override
    /**
     * {@inheritDoc}
     * @param record 待写入的向量记录（块 ID + 向量 + 版本）
     */
    public void record(KbQueryRecord record) {
        if (record == null) {
            return;
        }
        try {
            queryLogMapper.insert(toRow(record));
        } catch (RuntimeException e) {
            // 审计丢了不能影响这一轮回答；但要留 WARN，否则"为什么没有检索记录"会被当成没调用工具
            log.warn("知识库检索审计写入失败（不影响本次回答）userId={} query={} 原因={}",
                    record.userId(), record.query(), e.getMessage());
        }
    }

    private KbQueryLog toRow(KbQueryRecord record) {
        KbRetrieveResult result = record.result();
        List<KbPassage> passages = result == null || result.passages() == null
                ? List.of() : result.passages();
        String query = truncate(record.query());
        String raw = rawQueryOf(record.messageId(), query);

        KbQueryLog row = new KbQueryLog();
        row.setUserId(record.userId());
        row.setSessionId(record.sessionId());
        row.setMessageId(record.messageId());
        row.setRawQuery(raw);
        row.setRewrittenQuery(raw.equals(query) ? null : query);
        row.setCategory(record.category());
        row.setLexicalHits(result == null ? 0 : Math.max(0, result.lexicalHits()));
        row.setVectorHits(result == null ? 0 : Math.max(0, result.vectorHits()));
        row.setFusedIds(toJson(result == null ? List.of() : result.fusedIds()));
        row.setSelectedIds(toJson(chunkIdsOf(passages)));
        row.setTopScore(scoreOf(result));
        row.setDegraded(degradedOf(result, passages));
        row.setHit(passages.isEmpty() ? 0 : 1);
        // 低相关条数：只有"召回到了但没过下限"才 >0，用来区分"没收录"与"召回了都没用"
        row.setDroppedLowScore(result == null ? 0 : Math.max(0, result.droppedLowScore()));
        row.setInjectedTokens(injectedTokensOf(passages));
        row.setLatencyMs(latencyOf(result));
        return row;
    }

    /** 回查用户原话；查不到就退回检索词（见类注释：宁可把改写记成原话，也不要空着）。 */
    private String rawQueryOf(Long messageId, String fallback) {
        if (messageId == null) {
            return fallback;
        }
        try {
            ChatMessage message = chatMessageMapper.selectById(messageId);
            String text = message == null ? null : message.getContentText();
            if (text == null || text.isBlank()) {
                return fallback;
            }
            String flat = text.replaceAll("\\s+", " ").trim();
            return truncate(flat.isEmpty() ? fallback : flat);
        } catch (RuntimeException e) {
            log.debug("回查用户原话失败 messageId={}，改用检索词 原因={}", messageId, e.getMessage());
            return fallback;
        }
    }

    private String degradedOf(KbRetrieveResult result, List<KbPassage> passages) {
        if (result != null && result.degraded()) {
            return DEGRADED_VECTOR_DOWN;
        }
        return passages.isEmpty() ? DEGRADED_EMPTY : null;
    }

    private static BigDecimal scoreOf(KbRetrieveResult result) {
        double score = result == null ? 0.0 : result.topScore();
        // DECIMAL(5,4)：上限 9.9999，RRF 最大 2/61≈0.0328，四次小数足够看出名次差异
        return BigDecimal.valueOf(Math.max(0.0, score)).setScale(4, RoundingMode.HALF_UP);
    }

    private static Integer latencyOf(KbRetrieveResult result) {
        if (result == null) {
            return null;
        }
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, result.latencyMs()));
    }

    private static List<Long> chunkIdsOf(List<KbPassage> passages) {
        List<Long> ids = new ArrayList<>(passages.size());
        for (KbPassage passage : passages) {
            ids.add(passage.chunkId());
        }
        return ids;
    }

    private String toJson(List<Long> ids) {
        try {
            return jsonUtils.toJson(ids);
        } catch (RuntimeException e) {
            // 序列化失败不能连累整行：留空比写半个 JSON 好（列是 JSON 类型，半个会直接报错）
            log.debug("检索审计的 id 列表序列化失败，按空处理 原因={}", e.getMessage());
            return null;
        }
    }

    private static String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() <= MAX_QUERY_CHARS ? text : text.substring(0, MAX_QUERY_CHARS);
    }

    /**
     * 本次注入进 prompt 的估算 token（V121，给 {@code chat_context} 的 kb_passage 分片用）。
     *
     * <p>用 {@link ChunkTokens#estimate} 而不是注入 {@code TokenEstimator}：后者带 EWMA 校准状态，
     * 属于运行期预算模块；这里只要一个"同口径的相对量"，无状态估算就够，也不必为了写一条审计
     * 去依赖对话侧组件。
     *
     * <p>空列表返回 0 而不是 null：这一列有值时的语义是"确实注入了 0 token"，
     * 与"V121 之前的历史行没有值"（null）必须区分开。
     */
    private static int injectedTokensOf(List<KbPassage> passages) {
        int sum = 0;
        for (KbPassage passage : passages) {
            if (passage != null && passage.text() != null) {
                sum += ChunkTokens.estimate(passage.text());
            }
        }
        return sum;
    }
}
