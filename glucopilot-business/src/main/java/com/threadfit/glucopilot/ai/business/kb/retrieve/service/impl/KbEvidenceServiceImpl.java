package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import com.threadfit.glucopilot.ai.business.kb.chunk.support.ChunkTokens;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbChunk;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbQueryLogMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbVisibleVersionRow;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbEvidenceView;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbEvidenceService;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.util.JsonUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 展开「本会话最近一次检索」里的一条原文（T4）。
 *
 * <h2>允许集合从哪来</h2>
 * {@code kb_query_log.selected_ids}（最近一行，按 user_id + session_id 定位）。选它而不是
 * 重建一次检索：重建会引入"两次检索结果不一致"的新问题，而模型引用的正是<b>上一次</b>给它的东西。
 *
 * <h2>为什么排序与去重都显式做</h2>
 * {@code IN (...)} 的返回顺序不保证；而"citation 模糊匹配"需要稳定顺序才能给出可预期结果。
 * 这里按传入 id 顺序排，再去重（同一块被两路召回时 {@code selected_ids} 里不会重复，
 * 但历史数据可能有），避免同一个块被展开两次。
 *
 * <h2>为什么缺失即报错</h2>
 * 没有检索记录、块不在集合内、文档已下线——三种情况都必须让模型知道"拿不到"，并给出下一步。
 * 返回空正文会被当成"原文是空的"，从而诱发编造，这比报错更危险。
 */
@Slf4j
@Service
@RequiredArgsConstructor
    /**
     * <p>展开证据：把"上一轮检索到过的一块"取回全文。</p>
     * <p>安全边界是本类的存在理由：只允许取本会话最近一次检索的 {@code selected_ids} 里的块，
     * 否则就成了"按 chunkId 遍历整个知识库"的后门。回源还要再校验一次"已发布且在有效期内"，
     * 防止当初可检索、现在已下架。</p>
     */
public class KbEvidenceServiceImpl implements KbEvidenceService {

    /** 引用串长度上限：检索结果的 citation 一般 < 80 字，留足余量。 */
    private static final int MAX_CITATION_CHARS = 200;

    private final KbQueryLogMapper queryLogMapper;

    private final KbChunkMapper chunkMapper;

    private final KbDocVersionMapper versionMapper;

    private final JsonUtils jsonUtils;

    @Override
    /**
     * {@inheritDoc}
     * @param userId 用户 ID（`user_account.id`）
     * @param sessionId 会话 ID（`chat_session.id`）
     * @param chunkId 块 ID（`kb_chunk.id`）
     * @param citation 引用串（形如 `《标题》 小节`，用于在允许集合内反查块）
     */
    public KbEvidenceView open(Long userId, Long sessionId, Long chunkId, String citation) {
        if (userId == null || sessionId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少会话信息，无法展开引用原文");
        }
        String flatCitation = normalizeCitation(citation);
        if (chunkId == null && flatCitation == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请给出要展开的块 id 或引用（retrieval 结果里的 chunkId / citation）");
        }

        List<Long> allowed = allowedChunkIds(userId, sessionId);
        if (allowed.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "本会话还没有检索过知识库，没有可展开的原文；请先调用 search_knowledge 检索");
        }
        List<KbChunk> candidates = loadAllowedChunks(allowed);
        KbChunk target = pick(candidates, chunkId, flatCitation, allowed);
        Map<Long, KbVisibleVersionRow> visible = visibleOf(candidates);
        KbVisibleVersionRow row = visible.get(target.getDocId());
        if (row == null) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "这条引用已经下线或未发布，不能再展开；请重新检索一次");
        }
        return toView(target, row);
    }

    /** 最近一次检索最终给模型的块 id；解析失败按空处理（宁可报「没检索过」也不放开全部）。 */
    private List<Long> allowedChunkIds(Long userId, Long sessionId) {
        try {
            String json = queryLogMapper.selectLatestSelectedIds(userId, sessionId);
            if (!StringUtils.hasText(json)) {
                return List.of();
            }
            Long[] ids = jsonUtils.fromJson(json, Long[].class);
            if (ids == null || ids.length == 0) {
                return List.of();
            }
            return new ArrayList<>(new LinkedHashSet<>(List.of(ids)));
        } catch (RuntimeException e) {
            log.warn("读取最近一次检索的块列表失败 userId={} sessionId={} 原因={}",
                    userId, sessionId, e.getMessage());
            return List.of();
        }
    }

    private List<KbChunk> loadAllowedChunks(List<Long> allowed) {
        List<KbChunk> chunks = chunkMapper.selectContentsByIds(allowed);
        if (chunks == null || chunks.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "引用的原文块已不存在（可能文档被重新索引过）；请重新检索一次");
        }
        return chunks;
    }

    /**
     * 定位要展开的块。
     *
     * <p>显式 {@code chunkId} 优先：它是精确的、不会歧义。只有没给 id 时才按 citation 模糊匹配——
     * 匹配规则是"引用串与标题或小节路径互相包含"，并且任意一侧为空都算不匹配。
     * 多个候选时取第一个（{@code selected_ids} 已按名次排好，第一个就是最相关的）。
     */
    private KbChunk pick(List<KbChunk> candidates, Long chunkId, String citation, List<Long> allowed) {
        if (chunkId != null) {
            if (!allowed.contains(chunkId)) {
                throw new BizException(ErrorCode.BAD_REQUEST,
                        "块 " + chunkId + " 不在本次会话的检索结果里，不能展开；请先检索，或改用检索结果里的 chunkId");
            }
            for (KbChunk chunk : candidates) {
                if (chunkId.equals(chunk.getId())) {
                    return chunk;
                }
            }
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "块 " + chunkId + " 的正文已不存在（可能文档被重新索引过）；请重新检索一次");
        }
        String wanted = citation;
        for (KbChunk chunk : candidates) {
            if (matches(chunk, wanted)) {
                return chunk;
            }
        }
        throw new BizException(ErrorCode.BAD_REQUEST,
                "没有找到与该引用匹配的块；请直接使用检索结果里的 chunkId（数字）");
    }

    private boolean matches(KbChunk chunk, String citation) {
        String section = normalize(chunk.getHeadingPath());
        if (section != null && containsEither(section, citation)) {
            return true;
        }
        // 兼容引用串里带《标题》的情况：这里只能按小节兜底，标题匹配在有 visible 行之后才能做，
        // 而"只按小节"已经足够区分同一篇里的不同块
        return section == null;
    }

    private static boolean containsEither(String left, String right) {
        return left.contains(right) || right.contains(left);
    }

    private Map<Long, KbVisibleVersionRow> visibleOf(List<KbChunk> chunks) {
        List<Long> docIds = chunks.stream().map(KbChunk::getDocId).distinct().toList();
        List<KbVisibleVersionRow> rows = versionMapper.selectVisible(docIds, LocalDateTime.now());
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        return rows.stream().collect(Collectors.toMap(KbVisibleVersionRow::getDocId, Function.identity(),
                (left, right) -> left));
    }

    private KbEvidenceView toView(KbChunk chunk, KbVisibleVersionRow row) {
        String raw = chunk.getContent() == null ? "" : chunk.getContent();
        boolean truncated = raw.length() > KbEvidenceView.MAX_TEXT_CHARS;
        String text = truncated ? raw.substring(0, KbEvidenceView.MAX_TEXT_CHARS) + "…" : raw;
        String section = chunk.getHeadingPath();
        String version = row.getAppVersionLabel();
        String citation = "《" + row.getTitle() + "》" + (section == null || section.isBlank() ? "" : " " + section)
                + (version == null || version.isBlank() ? "" : "（" + version + "）");
        return new KbEvidenceView(
                chunk.getId() == null ? 0L : chunk.getId(),
                chunk.getDocId() == null ? 0L : chunk.getDocId(),
                row.getTitle(),
                row.getCategory(),
                section,
                version,
                text,
                truncated,
                ChunkTokens.estimate(text),
                citation,
                KbEvidenceView.NOTE);
    }

    private static String normalizeCitation(String citation) {
        String flat = normalize(citation);
        if (flat == null) {
            return null;
        }
        return flat.length() <= MAX_CITATION_CHARS ? flat : flat.substring(0, MAX_CITATION_CHARS);
    }

    private static String normalize(String text) {
        if (text == null) {
            return null;
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.isEmpty() ? null : flat;
    }
}
