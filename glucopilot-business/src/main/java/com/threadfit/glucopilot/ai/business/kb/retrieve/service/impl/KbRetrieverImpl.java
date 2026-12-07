package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbChunk;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkLexicalRow;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbChunkMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbVisibleVersionRow;
import com.threadfit.glucopilot.ai.business.kb.embed.KbEmbeddingClient;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbReranker;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbRetriever;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVectorHit;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVectorQuery;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVectorStore;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 双路召回 + RRF 融合 + 回源校验的最小实现。
 *
 * <h2>为什么用 RRF 而不是把两路分数加权</h2>
 * 词法分数是 MySQL 的 {@code MATCH} 值，向量分数是余弦相似度，两者量纲不同、还都随语料漂移
 * （实测 2 块语料时 {@code MATCH} 分数只有 5.7e-9）。给它们配权重等于给两个不可比的数强行找换算，
 * 语料一变权重就失效。RRF 只用名次：{@code Σ 1/(60 + rank)}，谁在两路里都靠前谁就上来。
 *
 * <h2>回源校验不是可选项</h2>
 * PG 里的向量是派生副本：发布后补索引失败、下架后清场失败，都会让 PG 比 MySQL 慢一拍。
 * 所以拿到候选后一定回 MySQL 问一次「这个版本现在还能不能被检索」，
 * 只认 {@code review_state='PUBLISHED'} 且在有效期内的行。
 *
 * <h2>失败语义</h2>
 * 向量那一路出问题（没配模型 / PG 不可用 / 调 embedding 报错）只降级为词法单路，
 * {@code degraded=true} 由调用方在给模型的话里说明；两路都空则返回空并附 {@code note}，
 * 让模型如实回答「没有收录」，而不是用自己的参数知识编一段。
 */
@Slf4j
@Service
@RequiredArgsConstructor
    /**
     * <p>在线检索：两路召回（MySQL ngram 词法 + PG 向量）→ RRF 融合 → 相关性过滤 →
     * 可选重排 → 同文档限额裁剪 → 回源校验 → 组装片段。</p>
     * <p>四个关键参数与理由：<ul>
     *   <li>{@code MAX_PER_DOC = 2}：单篇文档最多占 2 条，防止一篇长文档把上下文吃光；</li>
     *   <li>{@code RRF_K = 60}：按名次融合、不做分数归一化（两路分数不可比）；</li>
     *   <li>相关性下限（相似度 / 二元组重合）：低于下限直接丢弃，宁可给出"没收录"；</li>
     *   <li>重排开启时先放宽单文档限额取候选，重排后再裁剪——否则重排器没有可换的项。</li>
     * </ul></p>
     * <p>降级语义：向量侧不可用（没配 embedding、PG 不可达）时只用词法并标 {@code degraded=true}；
     * 两路都空返回带"未收录"话术的空结果，而不是抛异常——上层要能把它变成一次正常回答。</p>
     */
public class KbRetrieverImpl implements KbRetriever {

    /** 词法召回条数：只用于排序，不进模型上下文。 */
    static final int LEXICAL_LIMIT = 20;

    /** 向量召回条数。 */
    static final int VECTOR_LIMIT = 20;

    /** RRF 的平滑常数（业界常用 60）：越大越削弱"第一名"的优势。 */
    static final int RRF_K = 60;

    /** 同一篇文档最多贡献几块：防止一篇长文档把 5 条结果全占了。 */
    static final int MAX_PER_DOC = 2;

    /** 条数上限：再多模型读不完，还会挤掉当前话题。 */
    static final int MAX_TOP_K = 5;

    /** 单块正文截断：工具返回控制在几百字，细节让模型决定是否追问。 */
    static final int PASSAGE_MAX_CHARS = 400;

    private final KbChunkMapper chunkMapper;

    private final KbDocVersionMapper versionMapper;

    private final ObjectProvider<KbVectorStore> vectorStoreProvider;

    private final ObjectProvider<KbEmbeddingClient> embeddingClientProvider;
    private final AiKbProperties kbProperties;

    /**
     * 重排器（可选能力）。
     *
     * <p>注入真实实现而不是 {@code ObjectProvider}：重排器自身用 {@link KbReranker#available()}
     * 表达「这一刻能不能用」（开关 + 底模在不在），调用方据此跳过整段逻辑，
     * 比在容器层判存在更贴近「同一进程内开关可以热改」的事实。</p>
     */
    private final KbReranker reranker;

    @Override
    /** {@inheritDoc} */
    /**
     * 执行一次检索（顺序即语义，改动顺序前先读类注释）：
     * 词法召回 → 向量召回（不可用则降级）→ RRF 融合 → 相关性下限过滤 →
     * 可选重排 → 同文档限额裁剪 → 回源校验（已下架/过期的一律丢弃）→ 组装片段。
     * <p>任何一路出问题都降级而不是抛错：知识库是增强项，不能成为对话的失败点。</p>
     * @param query 问题、类目过滤、条数与可见范围
     * @return 片段列表、两路命中数、是否降级与给用户的说明
     * @param query 检索问句或 SQL 条件（按方法说明）
     */
    public KbRetrieveResult retrieve(KbRetrieveQuery query) {
        long started = System.currentTimeMillis();
        String keyword = normalize(query == null ? null : query.query());
        if (keyword == null) {
            return new KbRetrieveResult(List.of(), 0, 0, false, List.of(), 0.0, 0L,
                    "检索词为空，请给出要查的主题或问题", 0);
        }
        int topK = clampTopK(query.topK());
        List<String> categories = categoriesOf(query);

        List<KbChunkLexicalRow> lexical = lexicalHits(keyword);
        List<KbVectorHit> vector = List.of();
        boolean degraded = false;
        KbEmbeddingClient client = embeddingClientProvider.getIfAvailable();
        KbVectorStore store = vectorStoreProvider.getIfAvailable();
        if (client == null || store == null || !client.available() || !store.available()) {
            degraded = true;
        } else {
            try {
                float[] embedding = client.embed(keyword);
                List<KbVectorHit> hits = store.search(
                        new KbVectorQuery(embedding, client.model(), categories, VECTOR_LIMIT));
                vector = hits == null ? List.of() : hits;
            } catch (RuntimeException e) {
                degraded = true;
                log.warn("知识库向量召回降级，改用词法单路 query={} 原因={}", keyword, e.getMessage());
            }
        }

        Map<Long, Candidate> fused = fuse(lexical, vector);
        if (fused.isEmpty()) {
            return new KbRetrieveResult(List.of(), lexical.size(), vector.size(), degraded, List.of(), 0.0,
                    elapsed(started),
                    "知识库里没有检索到相关资料；请如实告诉用户「知识库暂时没有收录这个问题」，不要凭印象编造。", 0);
        }

        // 先按融合分排序，再回源校验：fusedIds 要反映"融合后的名次"，不受可见性影响
        List<Candidate> ordered = new ArrayList<>(fused.values());
        ordered.sort(Comparator.comparingDouble((Candidate c) -> c.score).reversed());
        List<Long> fusedIds = new ArrayList<>(ordered.size());
        for (Candidate candidate : ordered) {
            fusedIds.add(candidate.chunkId);
        }
        double topScore = ordered.isEmpty() ? 0.0 : ordered.get(0).score;

        Map<String, KbVisibleVersionRow> visible = visibleVersions(ordered, query.visibleAudiences());

        // 相关性下限：先按「任一通道给足证据」筛一遍，再做同文档限额与截断。
        // 顺序有讲究——限额（MAX_PER_DOC）与 topK 是"配额"，相关性是"资格"，
        // 先限额会把配额浪费在不相关的块上（库里只有一篇文档时尤其明显）。
        Map<Long, KbVectorHit> vectorByChunk = indexById(vector);
        Map<Long, KbChunk> candidateChunks = contentsOf(idsOf(ordered));
        int dropped = 0;
        List<Candidate> relevant = new ArrayList<>(ordered.size());
        for (Candidate candidate : ordered) {
            if (!visible.containsKey(key(candidate.docId, candidate.docVersion))) {
                continue;
            }
            KbChunk chunk = candidateChunks.get(candidate.chunkId);
            if (chunk == null) {
                continue;
            }
            if (!isRelevant(keyword, chunk.getContent(), vectorByChunk.get(candidate.chunkId))) {
                dropped++;
                continue;
            }
            relevant.add(candidate);
        }

        // 重排需要「比 topK 更多」的候选才有意义：同文档限额在这里先放开（授权 MAX_PER_DOC 在重排之后），
        // 否则同一篇文档的两块被限额挡掉、重排器手里只剩一条，等于没重排。
        boolean useRerank = reranker != null && reranker.available();
        int candidateLimit = useRerank
                ? Math.max(topK, kbProperties.getRetrieve().getRerank().getCandidates())
                : topK;
        int perDocLimit = useRerank ? Integer.MAX_VALUE : MAX_PER_DOC;
        List<Long> picked = pick(relevant, visible, categories, candidateLimit, perDocLimit);
        Map<Long, KbChunk> contents = contentsOf(picked);
        List<KbPassage> passages = new ArrayList<>(picked.size());
        for (Long chunkId : picked) {
            KbChunk chunk = contents.get(chunkId);
            if (chunk == null) {
                continue;
            }
            Candidate candidate = candidateOf(relevant, chunkId);
            KbVisibleVersionRow row = visible.get(key(candidate.docId, candidate.docVersion));
            passages.add(toPassage(row, chunk, candidate.score));
        }

        // 重排：只调顺序，不增删候选；随后按「同文档限额 + topK」裁剪。
        // 顺序反了就没意义——先裁后重排等于让重排器在已裁好的 2 条里挑，
        // 而真正该往前排的那一块往往就是被裁掉的（同文档第 3 块、或另一篇文档的第 1 块）。
        int reranked = 0;
        if (useRerank) {
            List<KbPassage> rerankedList = reranker.rerank(keyword, passages);
            reranked = rerankedList.size();
            passages = limitWithPerDocCap(rerankedList, topK);
        }

        String note = noteOf(passages, degraded, dropped);
        if (useRerank) {
            note = note + "（已重排：" + reranked + " → " + passages.size() + "）";
        }
        log.info("知识库检索 query={} 词法={} 向量={} 融合={} 低相关={} 命中={} 降级={} 耗时={}ms",
                keyword, lexical.size(), vector.size(), fusedIds.size(), dropped, passages.size(), degraded,
                elapsed(started));
        return new KbRetrieveResult(passages, lexical.size(), vector.size(), degraded,
                List.copyOf(fusedIds), topScore, elapsed(started), note, dropped);
    }

    /**
     * 一条候选是否"沾边"。
     *
     * <p>两条通道的证据性质不同，任一条达标即算相关：
     * 向量看余弦相似度（绝对量纲，可比），词法看查询与正文的字符二元组重合数（ngram 分数不可比，
     * 只能用重合当证据）。都不达标 = 这条只是把 top-k 填满的填充物，交出去只会让回答更像有依据。
     *
     * <p>为什么要考虑 {@code query} 长度：中文两个字的问题（例如"痛风"）切不出 2 组二元组，
     * 用固定阈值会把真命中全筛掉，所以短查询退化为"至少重合 1 组"。
     *
     * <p>两个阈值都设为 0 时完全不做判定（直接放行）：这是留给调参与单测的开关，
     * 生产默认 0.32/2 永不关闭——关掉它等于把"top-k 填充物"重新放回上下文。
     */
    private boolean isRelevant(String keyword, String content, KbVectorHit vectorHit) {
        double minSimilarity = kbProperties.getRetrieve().getMinVectorSimilarity();
        int configuredOverlap = kbProperties.getRetrieve().getMinQueryOverlap();
        if (minSimilarity <= 0 && configuredOverlap <= 0) {
            return true;
        }
        if (minSimilarity > 0 && vectorHit != null && vectorHit.score() >= minSimilarity) {
            return true;
        }
        if (configuredOverlap <= 0) {
            return false;
        }
        int required = keyword.length() < 4 ? 1 : configuredOverlap;
        return overlapOf(keyword, content) >= required;
    }

    /** 查询与正文共有的字符二元组个数（去空白与标点后再比，避免"、"和空格制造假重合）。 */
    static int overlapOf(String query, String content) {
        String q = compact(query);
        String c = compact(content);
        if (q.isEmpty() || c.isEmpty()) {
            return 0;
        }
        if (q.length() < 2) {
            return c.contains(q) ? 1 : 0;
        }
        int hits = 0;
        for (int i = 0; i + 1 < q.length(); i++) {
            if (c.contains(q.substring(i, i + 2))) {
                hits++;
            }
        }
        return hits;
    }

    private static String compact(String text) {
        if (text == null) {
            return "";
        }
        // \p{P} 覆盖中文标点、\p{S} 覆盖符号：只留字与数字，二元组才不会被标点切碎
        return text.replaceAll("[\\s\\p{P}\\p{S}]+", "").toLowerCase(Locale.ROOT);
    }

    private static Map<Long, KbVectorHit> indexById(List<KbVectorHit> vector) {
        Map<Long, KbVectorHit> map = new HashMap<>();
        for (KbVectorHit hit : vector) {
            if (hit != null) {
                map.put(hit.chunkId(), hit);
            }
        }
        return map;
    }

    private static List<Long> idsOf(List<Candidate> ordered) {
        List<Long> ids = new ArrayList<>(ordered.size());
        for (Candidate candidate : ordered) {
            ids.add(candidate.chunkId);
        }
        return ids;
    }

    private static Candidate candidateOf(List<Candidate> candidates, Long chunkId) {
        for (Candidate candidate : candidates) {
            if (candidate.chunkId == chunkId) {
                return candidate;
            }
        }
        // 走到这里说明 pick 返回了不在候选集里的 id——属于编程错误，用空壳兜住而不是抛异常
        return new Candidate(chunkId, 0L, null);
    }

    /** 空结果要说清成因：全被相关性下限筛掉、还是命中了但都下架了、还是真没收录。 */
    private static String noteOf(List<KbPassage> passages, boolean degraded, int dropped) {
        if (!passages.isEmpty()) {
            return degraded
                    ? "检索为词法单路（向量通道暂不可用），结果可能不全；引用时以原文为准。"
                    : "以下内容来自知识库原文，引用时请指明出自哪篇文档；没检索到的不要补写。";
        }
        if (dropped > 0) {
            return "召回到的内容与这个问题不相关（已按相关性下限过滤掉 " + dropped
                    + " 条），请如实告诉用户「知识库里没有对应的官方资料」，不要据此编造，也不要说成「已经查过但不方便说」。";
        }
        return "命中的内容都已下架或不在有效期内，请告诉用户知识库暂时查不到。";
    }

    /** 检索本体耗时：审计里要能看出"慢在检索还是慢在落库"。 */
    private static long elapsed(long started) {
        return Math.max(0L, System.currentTimeMillis() - started);
    }

    private List<KbChunkLexicalRow> lexicalHits(String keyword) {
        try {
            List<KbChunkLexicalRow> rows = chunkMapper.searchLexical(keyword, LEXICAL_LIMIT);
            return rows == null ? List.of() : rows;
        } catch (RuntimeException e) {
            log.warn("知识库词法召回失败 query={} 原因={}", keyword, e.getMessage());
            return List.of();
        }
    }

    private static Map<Long, Candidate> fuse(List<KbChunkLexicalRow> lexical, List<KbVectorHit> vector) {
        Map<Long, Candidate> fused = new LinkedHashMap<>();
        int rank = 0;
        for (KbChunkLexicalRow row : lexical) {
            if (row == null || row.getChunkId() == null) {
                continue;
            }
            rank++;
            fused.computeIfAbsent(row.getChunkId(),
                            id -> new Candidate(id, row.getDocId(), row.getDocVersion()))
                    .score += 1.0 / (RRF_K + rank);
        }
        rank = 0;
        for (KbVectorHit hit : vector) {
            if (hit == null) {
                continue;
            }
            rank++;
            fused.computeIfAbsent(hit.chunkId(),
                            id -> new Candidate(id, hit.docId(), hit.docVersion()))
                    .score += 1.0 / (RRF_K + rank);
        }
        return fused;
    }

    private Map<String, KbVisibleVersionRow> visibleVersions(Iterable<Candidate> candidates,
                                                                     java.util.List<String> audiences) {
        Set<Long> docIds = new LinkedHashSet<>();
        for (Candidate candidate : candidates) {
            docIds.add(candidate.docId);
        }
        Map<String, KbVisibleVersionRow> visible = new HashMap<>();
        if (docIds.isEmpty()) {
            return visible;
        }
        List<KbVisibleVersionRow> rows;
        try {
            rows = versionMapper.selectVisibleForAudience(docIds, LocalDateTime.now(), audiences);
        } catch (RuntimeException e) {
            log.error("知识库回源校验失败，本次检索按「不可检索」处理 docIds={}", docIds, e);
            return visible;
        }
        for (KbVisibleVersionRow row : rows) {
            visible.put(key(row.getDocId(), row.getDocVersion()), row);
        }
        return visible;
    }

    /**
     * 按给定顺序裁剪到 {@code topK}，并保证同一篇文档最多 {@link #MAX_PER_DOC} 块。
     *
     * <p>重排之后再做这一层：重排器可能把同一篇文档的三块排在最前，交给模型时说三遍同一件事，
     * 反而挤掉另一篇的关键信息。</p>
     */
    private static List<KbPassage> limitWithPerDocCap(List<KbPassage> ordered, int topK) {
        List<KbPassage> result = new ArrayList<>(Math.min(topK, ordered.size()));
        Map<Long, Integer> perDoc = new HashMap<>();
        for (KbPassage passage : ordered) {
            if (result.size() >= topK) {
                break;
            }
            int used = perDoc.getOrDefault(passage.docId(), 0);
            if (used >= MAX_PER_DOC) {
                continue;
            }
            perDoc.put(passage.docId(), used + 1);
            result.add(passage);
        }
        return result;
    }

    /** 按融合分顺序挑出最终要取的块：同文档最多 {@link #MAX_PER_DOC} 块，凑满 {@code topK} 为止。 */
    private static List<Long> pick(List<Candidate> ordered,
                                   Map<String, KbVisibleVersionRow> visible,
                                   List<String> categories,
                                   int topK) {
        return pick(ordered, visible, categories, topK, MAX_PER_DOC);
    }

    /**
     * 同 {@link #pick(List, Map, List, int)}，但可以由调用方指定「单文档最多几块」。
     *
     * <p>重排路径传 {@code Integer.MAX_VALUE}：先把候选放宽到 {@code candidates} 条交给重排器，
     * 由 {@link #limitWithPerDocCap} 在重排之后施加配额。</p>
     */
    private static List<Long> pick(List<Candidate> ordered,
                                   Map<String, KbVisibleVersionRow> visible,
                                   List<String> categories,
                                   int topK,
                                   int perDocLimit) {
        List<Long> ids = new ArrayList<>(topK);
        Map<Long, Integer> perDoc = new HashMap<>();
        for (Candidate candidate : ordered) {
            if (ids.size() >= topK) {
                break;
            }
            KbVisibleVersionRow row = visible.get(key(candidate.docId, candidate.docVersion));
            if (row == null) {
                continue;
            }
            if (!categories.isEmpty() && !categories.contains(upper(row.getCategory()))) {
                continue;
            }
            int used = perDoc.getOrDefault(candidate.docId, 0);
            if (used >= perDocLimit) {
                continue;
            }
            perDoc.put(candidate.docId, used + 1);
            ids.add(candidate.chunkId);
        }
        return ids;
    }

    private Map<Long, KbChunk> contentsOf(List<Long> ids) {
        Map<Long, KbChunk> map = new HashMap<>();
        if (ids.isEmpty()) {
            return map;
        }
        List<KbChunk> rows = chunkMapper.selectContentsByIds(ids);
        for (KbChunk row : rows) {
            map.put(row.getId(), row);
        }
        return map;
    }

    private static KbPassage toPassage(KbVisibleVersionRow version, KbChunk chunk, double score) {
        String content = chunk.getContent() == null ? "" : chunk.getContent();
        boolean truncated = content.length() > PASSAGE_MAX_CHARS;
        String text = truncated ? content.substring(0, PASSAGE_MAX_CHARS) + "…" : content;
        return new KbPassage(
                version.getDocId(),
                version.getDocVersion(),
                chunk.getId(),
                version.getTitle(),
                version.getCategory(),
                version.getAppVersionLabel(),
                chunk.getHeadingPath(),
                text,
                score,
                truncated);
    }

    private static List<String> categoriesOf(KbRetrieveQuery query) {
        if (query == null || !query.filtersByCategory()) {
            return List.of();
        }
        String raw = query.category().trim().toUpperCase(Locale.ROOT);
        return raw.isEmpty() ? List.of() : List.of(raw);
    }

    private static int clampTopK(int topK) {
        if (topK <= 0) {
            return 3;
        }
        return Math.min(topK, MAX_TOP_K);
    }

    private static String normalize(String text) {
        if (text == null) {
            return null;
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.isEmpty() ? null : flat;
    }

    private static String upper(String text) {
        return text == null ? "" : text.toUpperCase(Locale.ROOT);
    }

    private static String key(Long docId, Integer docVersion) {
        return docId + ":" + docVersion;
    }

    private static final class Candidate {

        private final long chunkId;

        private final long docId;

        private final Integer docVersion;

        private double score;

        private Candidate(long chunkId, long docId, Integer docVersion) {
            this.chunkId = chunkId;
            this.docId = docId;
            this.docVersion = docVersion;
        }
    }
}
