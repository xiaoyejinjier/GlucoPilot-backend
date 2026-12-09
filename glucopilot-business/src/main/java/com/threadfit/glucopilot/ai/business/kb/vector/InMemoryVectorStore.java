package com.threadfit.glucopilot.ai.business.kb.vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内实现：把所有向量放在一个 {@code Map} 里，检索时全表算余弦。
 *
 * <h2>它存在的意义</h2>
 * 与 {@code InMemoryLeaseGuard} / {@code InMemoryCacheStore} 同一套理由：
 * <ul>
 *   <li>单测不需要一个 PG 实例，CI 也不必为向量检索起容器；</li>
 *   <li>没有 PG 的部署可以跑通整条链路（只是命中率与规模受限），而不是整个知识库不可用。</li>
 * </ul>
 *
 * <h2>它不是"另一种生产实现"</h2>
 * 这里没有索引、没有分页、没有并发优化：{@code n} 条向量每条算一次内积。1e3~1e4 量级下
 * 它就是毫秒级，但到 1e5 就该走 pgvector 了。语义严格对齐 {@link PgVectorStore}：
 * 余弦相似度、按分数降序、按 {@code embedModel} 隔离、按 category 过滤。
 */
public class InMemoryVectorStore implements KbVectorStore {

    private record Stored(String embedModel, KbVector row) {
    }

    /** key = chunkId。同一 chunkId 换模型时直接覆盖——同一时刻只允许一个模型服务检索。 */
    private final Map<Long, Stored> byChunkId = new ConcurrentHashMap<>();

    @Override
    /** {@inheritDoc} */
    public boolean available() {
        return true;
    }

    @Override
    /**
     * {@inheritDoc}
     * @param embedModel 向量模型标识（与 PG 里的 `embed_model` 同值，不同模型的向量不可比较）
     * @param rows 数据库返回行（列名已由 `@Select` 别名对齐到字段）
     */
    public void upsertAll(String embedModel, List<KbVector> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        if (embedModel == null || embedModel.isBlank()) {
            throw new IllegalArgumentException("embedModel 不能为空");
        }
        for (KbVector row : rows) {
            byChunkId.put(row.chunkId(), new Stored(embedModel, row));
        }
    }

    @Override
    /**
     * {@inheritDoc}
     * @param docId 文档 ID（`kb_doc.id`）
     */
    public int deleteByDoc(long docId) {
        List<Long> victims = new ArrayList<>();
        byChunkId.forEach((chunkId, stored) -> {
            if (stored.row().docId() == docId) {
                victims.add(chunkId);
            }
        });
        victims.forEach(byChunkId::remove);
        return victims.size();
    }

    @Override
    /**
     * {@inheritDoc}
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 版本号（`kb_doc_version.doc_version`）
     */
    public int deleteByDocVersion(long docId, int docVersion) {
        List<Long> victims = new ArrayList<>();
        byChunkId.forEach((chunkId, stored) -> {
            if (stored.row().docId() == docId && stored.row().docVersion() == docVersion) {
                victims.add(chunkId);
            }
        });
        victims.forEach(byChunkId::remove);
        return victims.size();
    }

    @Override
    /**
     * {@inheritDoc}
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 版本号（`kb_doc_version.doc_version`）
     * @param embedModel 向量模型标识（只清这个模型的向量）
     * @param keepChunkIds 需要保留的块 ID（重切后仍然存在的块）
     */
    public int deleteByDocVersionExcept(long docId, int docVersion, String embedModel,
                                        Collection<Long> keepChunkIds) {
        Set<Long> keep = keepChunkIds == null ? Set.of() : new HashSet<>(keepChunkIds);
        List<Long> victims = new ArrayList<>();
        byChunkId.forEach((chunkId, stored) -> {
            if (stored.row().docId() == docId
                    && stored.row().docVersion() == docVersion
                    && stored.embedModel().equals(embedModel)
                    && !keep.contains(chunkId)) {
                victims.add(chunkId);
            }
        });
        victims.forEach(byChunkId::remove);
        return victims.size();
    }
    @Override
    /**
     * {@inheritDoc}
     * @param query 检索问句或 SQL 条件（按方法说明）
     */
    public List<KbVectorHit> search(KbVectorQuery query) {
        if (query == null) {
            return List.of();
        }
        List<KbVectorHit> hits = new ArrayList<>();
        for (Stored stored : byChunkId.values()) {
            if (!stored.embedModel().equals(query.embedModel())) {
                continue;
            }
            KbVector row = stored.row();
            if (query.filtersByCategory() && !query.categories().contains(row.category())) {
                continue;
            }
            if (row.dim() != query.dim()) {
                // 与 PgVectorStore 一致：维度不匹配是配置错误，必须炸出来而不是静默跳过
                throw new IllegalArgumentException(
                        "向量维度不匹配：库内 " + row.dim() + "，本次查询 " + query.dim());
            }
            hits.add(new KbVectorHit(row.chunkId(), row.docId(), row.docVersion(), row.category(),
                    cosine(query.embedding(), row.embedding())));
        }
        hits.sort(Comparator.comparingDouble(KbVectorHit::score).reversed());
        return hits.size() > query.limit() ? List.copyOf(hits.subList(0, query.limit())) : List.copyOf(hits);
    }

    /** 当前索引里的条数，仅供测试断言。 */
    public int size() {
        return byChunkId.size();
    }

    /** 余弦相似度；任一向量为零向量时返回 0（与 pgvector 的 `<=>` 在零向量上不可比这一事实对齐）。 */
    static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
