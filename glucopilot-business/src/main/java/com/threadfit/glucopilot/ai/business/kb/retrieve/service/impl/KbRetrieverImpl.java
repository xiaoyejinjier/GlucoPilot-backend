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
import com.threadfit.glucopilot.ai.business.kb.vector.KbVectorStore;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;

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
 * 知识库在线检索的实现：一次调用走完「双路召回 → RRF 融合 → 回源校验 → 资格过滤 → 配额裁剪 →（可选）重排 → 组装片段」。
 *
 * <h2>为什么用 RRF 而不是把两路分数加权</h2>
 * 词法分数是 MySQL 的 {@code MATCH} 值，向量分数是余弦相似度，两者量纲不同、还都随语料漂移
 * （实测 2 块语料时 {@code MATCH} 分数只有 5.7e-9）。给它们配权重等于给两个不可比的数强行找换算，
 * 语料一变权重就失效。RRF 只用名次：{@code Σ 1/(60 + rank)}，谁在两路里都靠前谁就上来。
 *
 * <h2>回源校验不是可选项</h2>
 * PG 里的向量是派生副本：发布后补索引失败、下架后清场失败，都会让 PG 比 MySQL 慢一拍。
 * 所以拿到候选后一定回 MySQL 问一次「这个版本现在还能不能被检索」，只认
 * {@code review_state='PUBLISHED'} 且在有效期内的行；校验本身失败时按「不可检索」处理（fail-closed）。
 *
 * <h2>失败语义</h2>
 * 知识库是增强项，不能成为对话的失败点：向量那一路出问题只降级为词法单路并标 {@code degraded}；
 * 两路都空则返回空结果附带 {@code note}，让模型如实回答「没有收录」，而不是用自己的参数知识编一段。
 *
 * <h2>阅读顺序</h2>
 * {@link #retrieve(KbRetrieveQuery)} 只做编排，语义细节在各自的方法上：
 * {@link #recall} → {@link #fuse} → {@link #visibleOf}/{@link #contentsOf} →
 * {@link #gate} → {@link #quota} → {@link #passagesOf} → {@link #capPerDoc}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KbRetrieverImpl implements KbRetriever {

    /** 词法召回条数：只用于排序，不进模型上下文。 */
    static final int LEXICAL_LIMIT = 20;

    /** 向量召回条数。 */
    static final int VECTOR_LIMIT = 20;

    /** RRF 的平滑常数（业界常用 60）：越大越削弱「第一名」的优势。 */
    static final int RRF_K = 60;

    /** 同一篇文档最多贡献几块：防止一篇长文档把 5 条结果全占了。 */
    static final int MAX_PER_DOC = 2;

    /** 条数上限：再多模型读不完，还会挤掉当前话题。 */
    static final int MAX_TOP_K = 5;

    /** 单块正文截断：工具返回控制在几百字，细节让模型决定是否追问。 */
    static final int PASSAGE_MAX_CHARS = 400;

    /** 两路都没召回时的说明：明确要求模型承认「没收录」，避免编造。 */
    private static final String EMPTY_RECALL_NOTE =
            "知识库里没有检索到相关资料；请如实告诉用户「知识库暂时没有收录这个问题」，不要凭印象编造。";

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

    /**
     * 执行一次检索。入参里的 {@code topK} 会被夹到 1~{@link #MAX_TOP_K}，
     * {@code category} 为空表示不限类目。
     *
     * <p>顺序即语义（改顺序前先读类注释）：资格（相关性）先于配额（topK 与同文档限额），
     * 否则配额会被不相关的块占掉；重排先于配额，否则重排器手里没有可换的项。</p>
     *
     * @param query 检索条件；{@code null} 视为无检索词
     * @return 片段列表、两路命中数、是否降级及原因、给模型的说明
     */
    @Override
    public KbRetrieveResult retrieve(KbRetrieveQuery query) {
        long started = System.currentTimeMillis();
        String keyword = normalize(query == null ? null : query.query());
        if (keyword == null) {
            return new KbRetrieveResult(List.of(), 0, 0, false, List.of(), 0.0, 0L,
                    "检索词为空，请给出要查的主题或问题", 0);
        }
        int topK = clampTopK(query.topK());
        List<String> categories = categoriesOf(query);

        Recall recall = recall(keyword, categories);
        List<Candidate> ordered = fuse(recall.lexical(), recall.vector());
        if (ordered.isEmpty()) {
            return new KbRetrieveResult(List.of(), recall.lexicalCount(), recall.vectorCount(), recall.degraded(),
                    List.of(), 0.0, elapsed(started), EMPTY_RECALL_NOTE, 0);
        }
        double topScore = ordered.get(0).score();
        List<Long> fusedIds = idsOf(ordered);

        // 回源与正文各查一次：正文同时供「资格判定」与「组装片段」使用，避免同一批 id 读两遍
        Visibility visibility = visibleOf(ordered, query.visibleAudiences());
        Map<Long, KbChunk> contents = contentsOf(fusedIds);
        Gate gate = gate(ordered, contents, visibility, categories, keyword, indexById(recall.vector()));
        if (gate.passed().isEmpty() && recall.degraded()) {
            log.debug("知识库检索降级且无可用候选 query={} 降级原因={}", keyword, recall.degradeReason());
        }

        // 重排需要「比 topK 更多」的候选才有意义：同文档限额在这里先放开，由 capPerDoc 在重排之后施加，
        // 否则同一篇文档的两块被限额挡掉、重排器手里只剩一条，等于没重排。
        boolean useRerank = reranker != null && reranker.available();
        int candidateLimit = useRerank
                ? Math.max(topK, kbProperties.getRetrieve().getRerank().getCandidates())
                : topK;
        int perDocLimit = useRerank ? Integer.MAX_VALUE : MAX_PER_DOC;

        List<Candidate> picked = quota(gate.passed(), candidateLimit, perDocLimit);
        List<KbPassage> passages = passagesOf(picked, contents, visibility);
        int reranked = 0;
        if (useRerank) {
            List<KbPassage> rerankedList = reranker.rerank(keyword, passages);
            reranked = rerankedList.size();
            passages = capPerDoc(rerankedList, topK);
        }

        String note = noteOf(passages, recall.degraded(), gate.droppedByRelevance(), visibility.failed());
        if (useRerank) {
            note = note + "（已重排：" + reranked + " → " + passages.size() + "）";
        }
        log.info("知识库检索 query={} 词法={} 向量={} 融合={} 低相关={} 命中={} 降级={} 降级原因={} 耗时={}ms",
                keyword, recall.lexicalCount(), recall.vectorCount(), fusedIds.size(), gate.droppedByRelevance(),
                passages.size(), recall.degraded(), recall.degradeReason(), elapsed(started));
        return new KbRetrieveResult(passages, recall.lexicalCount(), recall.vectorCount(), recall.degraded(),
                List.copyOf(fusedIds), topScore, elapsed(started), note, gate.droppedByRelevance());
    }

    // ────────────────────────────── 召回 ──────────────────────────────

    /**
     * 双路召回。
     *
     * <p>向量通道的三种不可用（未装配、{@code available=false}、调用抛异常）统一折成
     * {@code degraded + 原因}，只走词法；词法自己失败时 {@link #lexicalHits} 已有兜底，
     * 所以这里永远返回一个可用的 {@link Recall}，不向上抛。</p>
     *
     * @param keyword    已归一化的检索词
     * @param categories 类目白名单，空表示不限
     * @return 两路命中与降级信息
     */
    private Recall recall(String keyword, List<String> categories) {
        List<KbChunkLexicalRow> lexical = lexicalHits(keyword);
        KbEmbeddingClient client = embeddingClientProvider.getIfAvailable();
        KbVectorStore store = vectorStoreProvider.getIfAvailable();
        if (client == null || store == null) {
            return new Recall(lexical, List.of(), true, "向量通道未装配");
        }
        if (!client.available()) {
            return new Recall(lexical, List.of(), true, "embedding 模型不可用");
        }
        if (!store.available()) {
            return new Recall(lexical, List.of(), true, "向量库不可用");
        }
        try {
            float[] embedding = client.embed(keyword);
            List<KbVectorHit> hits = store.search(
                    new KbVectorQuery(embedding, client.model(), categories, VECTOR_LIMIT));
            // 空结果不是降级：语料里确实没有相近内容，与「通道坏了」是两件事
            return new Recall(lexical, hits == null ? List.of() : hits, false, null);
        } catch (RuntimeException e) {
            log.warn("知识库向量召回降级，改用词法单路 query={} 原因={}", keyword, e.getMessage());
            return new Recall(lexical, List.of(), true, "向量检索异常：" + e.getMessage());
        }
    }

    /** 词法召回（MySQL ngram）；失败只记日志并返回空表，让这次检索退化为「向量单路或空」。 */
    private List<KbChunkLexicalRow> lexicalHits(String keyword) {
        try {
            List<KbChunkLexicalRow> rows = chunkMapper.searchLexical(keyword, LEXICAL_LIMIT);
            return rows == null ? List.of() : rows;
        } catch (RuntimeException e) {
            log.warn("知识库词法召回失败 query={} 原因={}", keyword, e.getMessage());
            return List.of();
        }
    }

    // ────────────────────────────── 融合 ──────────────────────────────

    /**
     * RRF 融合：以 {@code chunkId} 为身份合并两路，按名次累加 {@code 1/(RRF_K + rank)}，最后按分数降序冻结。
     *
     * <p>以 {@code kb_chunk.id} 作为身份是安全的：它是全库自增主键（{@code pk_kbc_id}），
     * 同一块的不同版本也是两行（{@code uk_kbc_doc_ver_idx}）。若将来换存储把 point id 改成
     * {@code docId:index}，这里必须改成 {@code (docId, chunkIndex)} 去重。</p>
     *
     * <p>排序用稳定排序：分数相同时保持「先词法后向量」的插入顺序，结果可复现。</p>
     */
    private static List<Candidate> fuse(List<KbChunkLexicalRow> lexical, List<KbVectorHit> vector) {
        Map<Long, Fusion> merged = new LinkedHashMap<>();
        int rank = 0;
        for (KbChunkLexicalRow row : lexical) {
            if (row == null || row.getChunkId() == null) {
                continue;
            }
            rank++;
            merged.computeIfAbsent(row.getChunkId(),
                    id -> new Fusion(id, row.getDocId(), row.getDocVersion())).addRank(rank);
        }
        rank = 0;
        for (KbVectorHit hit : vector) {
            if (hit == null) {
                continue;
            }
            rank++;
            merged.computeIfAbsent(hit.chunkId(),
                    id -> new Fusion(id, hit.docId(), hit.docVersion())).addRank(rank);
        }
        List<Candidate> ordered = new ArrayList<>(merged.size());
        for (Fusion fusion : merged.values()) {
            ordered.add(fusion.freeze());
        }
        ordered.sort(Comparator.comparingDouble(Candidate::score).reversed());
        return ordered;
    }

    // ────────────────────────────── 回源 ──────────────────────────────

    /**
     * 回源校验：向 MySQL 确认「这些 docId 的版本现在还是不是可检索的 PUBLISHED 行」。
     *
     * <p>查询失败时返回 {@code failed=true} 与空表：调用方据此把结果当「不可检索」处理，
     * 并在 {@code note} 里说「版本状态校验失败」而不是「已下架」——这两种情况对用户的含义完全不同。</p>
     *
     * @param candidates 融合后的候选（只用到其中的 docId）
     * @param audiences  受众过滤（给用户 / 给医生）
     * @return 可见版本索引与校验是否失败
     */
    private Visibility visibleOf(List<Candidate> candidates, List<String> audiences) {
        Set<Long> docIds = new LinkedHashSet<>();
        for (Candidate candidate : candidates) {
            docIds.add(candidate.docId());
        }
        if (docIds.isEmpty()) {
            return new Visibility(Map.of(), false);
        }
        List<KbVisibleVersionRow> rows;
        try {
            rows = versionMapper.selectVisibleForAudience(docIds, LocalDateTime.now(), audiences);
        } catch (RuntimeException e) {
            log.error("知识库回源校验失败，本次检索按「不可检索」处理 docIds={}", docIds, e);
            return new Visibility(Map.of(), true);
        }
        Map<String, KbVisibleVersionRow> visible = new HashMap<>();
        if (rows != null) {
            for (KbVisibleVersionRow row : rows) {
                visible.put(key(row.getDocId(), row.getDocVersion()), row);
            }
        }
        return new Visibility(visible, false);
    }

    /** 批量取正文；缺行不报错（脏数据时后续按「无正文」跳过）。 */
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

    // ────────────────────────────── 资格 ──────────────────────────────

    /**
     * 资格过滤：留下「版本可见 + 正文存在 + 与问句相关 + 类目匹配」的候选，并统计被相关性下限筛掉的数量。
     *
     * <p>顺序不能调换：相关性判定在类目之前，这样 {@code droppedByRelevance} 的口径是
     * 「召回到了但内容不沾边」，与类目无关；类目只是配额层面的偏好，不参与「不相关」的计数。</p>
     *
     * @param ordered       按融合分排序的候选
     * @param contents      候选正文
     * @param visibility    回源结果
     * @param categories    类目白名单
     * @param keyword       检索词
     * @param vectorByChunk 向量命中（提供相似度证据）
     * @return 通过资格过滤的候选与被筛掉的数量
     */
    private Gate gate(List<Candidate> ordered,
                      Map<Long, KbChunk> contents,
                      Visibility visibility,
                      List<String> categories,
                      String keyword,
                      Map<Long, KbVectorHit> vectorByChunk) {
        List<Candidate> passed = new ArrayList<>(ordered.size());
        int dropped = 0;
        for (Candidate candidate : ordered) {
            KbVisibleVersionRow row = visibility.rows().get(key(candidate.docId(), candidate.docVersion()));
            if (row == null) {
                // 未发布、已下架、超出有效期、受众不符：都在这一条 SQL 里被排除了
                continue;
            }
            KbChunk chunk = contents.get(candidate.chunkId());
            if (chunk == null) {
                continue;
            }
            if (!isRelevant(keyword, chunk.getContent(), vectorByChunk.get(candidate.chunkId()))) {
                dropped++;
                continue;
            }
            if (!categories.isEmpty() && !categories.contains(upper(row.getCategory()))) {
                continue;
            }
            if (chunk.getDocId() != null && chunk.getDocId() != candidate.docId()) {
                // 召回路径与正文的文档归属不一致：不改变行为，只留一条可追的痕迹
                log.warn("知识库候选的文档归属不一致 chunkId={} 召回={} 库里={}",
                        candidate.chunkId(), candidate.docId(), chunk.getDocId());
            }
            passed.add(candidate);
        }
        return new Gate(List.copyOf(passed), dropped);
    }

    /**
     * 一条候选是否「沾边」。
     *
     * <p>两条通道的证据性质不同，任一条达标即算相关：向量看余弦相似度（绝对量纲，可比），
     * 词法看查询与正文的字符二元组重合数（ngram 分数不可比，只能用重合当证据）。
     * 都不达标 = 这条只是把 top-k 填满的填充物，交出去只会让回答更像有依据。</p>
     *
     * <p>为什么要考虑 {@code keyword} 长度：中文两个字的问题（例如「痛风」）切不出 2 组二元组，
     * 用固定阈值会把真命中全筛掉，所以短查询退化为「至少重合 1 组」。</p>
     *
     * <p>两个阈值都设为 0 时完全不做判定（直接放行）：这是留给调参与单测的开关，
     * 生产默认 0.32/2 永不关闭——关掉它等于把「top-k 填充物」重新放回上下文。</p>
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

    /** 查询与正文共有的字符二元组个数（去空白与标点后再比，避免「、」和空格制造假重合）。 */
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

    // ────────────────────────────── 配额 ──────────────────────────────

    /**
     * 按融合分顺序取块，凑满 {@code limit} 为止，且同一篇文档最多 {@code perDocLimit} 块。
     *
     * <p>重排路径传 {@code Integer.MAX_VALUE}：先把候选放宽到配置的 {@code rerank.candidates} 条交给重排器，
     * 配额由重排后的 {@link #capPerDoc} 施加。</p>
     */
    private static List<Candidate> quota(List<Candidate> ordered, int limit, int perDocLimit) {
        List<Candidate> picked = new ArrayList<>(Math.min(limit, ordered.size()));
        Map<Long, Integer> perDoc = new HashMap<>();
        for (Candidate candidate : ordered) {
            if (picked.size() >= limit) {
                break;
            }
            int used = perDoc.getOrDefault(candidate.docId(), 0);
            if (used >= perDocLimit) {
                continue;
            }
            perDoc.put(candidate.docId(), used + 1);
            picked.add(candidate);
        }
        return picked;
    }

    /**
     * 重排之后按「同文档最多 {@link #MAX_PER_DOC} 块 + 最多 {@code limit} 块」裁剪。
     *
     * <p>重排器可能把同一篇文档的三块排在最前，交给模型时说三遍同一件事，反而挤掉另一篇的关键信息。</p>
     */
    private static List<KbPassage> capPerDoc(List<KbPassage> ordered, int limit) {
        List<KbPassage> result = new ArrayList<>(Math.min(limit, ordered.size()));
        Map<Long, Integer> perDoc = new HashMap<>();
        for (KbPassage passage : ordered) {
            if (result.size() >= limit) {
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

    // ────────────────────────────── 组装 ──────────────────────────────

    /** 把选中的候选组装成片段（标题/类目/版本号取回源行，正文取自 {@code kb_chunk}）。 */
    private static List<KbPassage> passagesOf(List<Candidate> picked,
                                              Map<Long, KbChunk> contents,
                                              Visibility visibility) {
        List<KbPassage> passages = new ArrayList<>(picked.size());
        for (Candidate candidate : picked) {
            KbChunk chunk = contents.get(candidate.chunkId());
            if (chunk == null) {
                continue;
            }
            KbVisibleVersionRow row = visibility.rows().get(key(candidate.docId(), candidate.docVersion()));
            if (row == null) {
                continue;
            }
            passages.add(toPassage(row, chunk, candidate.score()));
        }
        return passages;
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

    /**
     * 空结果要说清成因：全被相关性下限筛掉、回源校验本身失败、还是命中了但都下架了、还是真没收录。
     *
     * <p>四种成因对用户的含义完全不同，所以不能合并成一句话——「校验失败」是系统问题，
     * 「已下架」是内容状态，说错了会让模型把系统故障讲成内容不存在。</p>
     */
    private static String noteOf(List<KbPassage> passages, boolean degraded, int dropped, boolean visibleFailed) {
        if (!passages.isEmpty()) {
            return degraded
                    ? "检索为词法单路（向量通道暂不可用），结果可能不全；引用时以原文为准。"
                    : "以下内容来自知识库原文，引用时请指明出自哪篇文档；没检索到的不要补写。";
        }
        if (dropped > 0) {
            return "召回到的内容与这个问题不相关（已按相关性下限过滤掉 " + dropped
                    + " 条），请如实告诉用户「知识库里没有对应的官方资料」，不要据此编造，也不要说成「已经查过但不方便说」。";
        }
        if (visibleFailed) {
            return "知识库检索暂不可用（版本状态校验失败），请告诉用户稍后再试，不要凭印象作答。";
        }
        return "命中的内容都已下架或不在有效期内，请告诉用户知识库暂时查不到。";
    }

    // ────────────────────────────── 小工具 ──────────────────────────────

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
            ids.add(candidate.chunkId());
        }
        return ids;
    }

    /** 检索本体耗时：审计里要能看出「慢在检索还是慢在落库」。 */
    private static long elapsed(long started) {
        return Math.max(0L, System.currentTimeMillis() - started);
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

    // ────────────────────────────── 内部类型 ──────────────────────────────

    /**
     * 融合后的候选。
     *
     * @param chunkId    {@code kb_chunk.id}
     * @param docId      文档 id（取自召回路径，与正文行不一致时会记一条 warn）
     * @param docVersion 版本号
     * @param score      RRF 分数
     */
    private record Candidate(long chunkId, long docId, Integer docVersion, double score) {
    }

    /**
     * 双路召回的结果。
     *
     * @param lexical       词法命中
     * @param vector        向量命中
     * @param degraded      向量通道是否降级
     * @param degradeReason 降级原因（未降级时 {@code null}）
     */
    private record Recall(List<KbChunkLexicalRow> lexical,
                          List<KbVectorHit> vector,
                          boolean degraded,
                          String degradeReason) {

        int lexicalCount() {
            return lexical.size();
        }

        int vectorCount() {
            return vector.size();
        }
    }

    /**
     * 回源校验的结果。
     *
     * @param rows   可见版本（key 为 {@code docId:docVersion}）
     * @param failed 查询是否失败（失败时 {@code rows} 为空，等价于「都不可检索」）
     */
    private record Visibility(Map<String, KbVisibleVersionRow> rows, boolean failed) {
    }

    /**
     * 资格过滤的结果。
     *
     * @param passed              通过资格过滤的候选
     * @param droppedByRelevance  被相关性下限筛掉的数量
     */
    private record Gate(List<Candidate> passed, int droppedByRelevance) {
    }

    /** 融合累加器：同名次累加，冻结成不可变的 {@link Candidate}。 */
    private static final class Fusion {

        private final long chunkId;

        private final long docId;

        private final Integer docVersion;

        private double score;

        private Fusion(long chunkId, long docId, Integer docVersion) {
            this.chunkId = chunkId;
            this.docId = docId;
            this.docVersion = docVersion;
        }

        private void addRank(int rank) {
            score += 1.0 / (RRF_K + rank);
        }

        private Candidate freeze() {
            return new Candidate(chunkId, docId, docVersion, score);
        }
    }
}
