package com.threadfit.glucopilot.ai.business.kb.vector;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * pgvector 实现：向量存在独立的 PostgreSQL 实例里（表 {@code vector_store.kb_chunk_vec}），
 * 与业务 MySQL 分离，用独立的、很小的连接池。
 *
 * <h2>为什么 JDBC 直写而不走 MyBatis</h2>
 * 这是第二个数据源。MyBatis-Plus 的主配置只认一个 {@code DataSource}，为了几张向量表去配
 * 多数据源（路由、事务管理器、Mapper 扫描冲突）不划算；而这里的 SQL 只有五条，且都很短。
 *
 * <h2>为什么 SQL 里到处是全限定名</h2>
 * 连接的 {@code search_path} 不会自动包含 {@code vector_store}（除非在 URL 里写
 * {@code currentSchema}），而 schema 又不是保证不会变的常量。全限定名让"连上哪个库都能跑对"，
 * 代价只是 SQL 长一点。
 *
 * <h2>为什么 {@code hnsw.ef_search} 每次检索前都设一遍</h2>
 * 它是<b>会话级</b>参数，而连接来自池子、会被复用：设一次不保证下一条查询还是这个连接。
 * 用 {@code set_config(..., false)}（非事务级）在每次检索前显式设置，语义确定且无需事务；
 * 值来自配置里校验过的整数，不拼接字符串。
 */
@Slf4j
    /**
     * <p>PG + pgvector 的向量存储：一张 {@code vector_store.kb_chunk_vec}，余弦距离 + HNSW 索引。</p>
     * <p>这里只存"chunkId → 向量"与几个冗余过滤列（doc_id/category/embed_model/doc_version）。
     * 正文、审阅状态、有效期都不在这里——它们留在 MySQL，检索后由上层回源校验。
     * 这就是"PG 是索引副本、MySQL 是真相"的分工。</p>
     * <p>两个实现细节：<ul>
     *   <li>每次查询前 {@code set_config('hnsw.ef_search', ...)}：连接来自池子，
     *       会话级参数不设就可能是别人的值；</li>
     *   <li>可用性探测带 30 秒缓存：PG 挂掉时不要让每次检索都等一次连接超时。</li>
     * </ul></p>
     */
public class PgVectorStore implements KbVectorStore {

    /** schema 会被拼进 SQL，只允许标识符字符，防止配置写错时变成注入点。 */
    private static final Pattern SCHEMA_PATTERN = Pattern.compile("^[a-z_][a-z0-9_]{0,62}$");

    /** 可用性探测的缓存时长：检索是低频路径，30 秒足够避免每条都打一次连接。 */
    private static final long PROBE_INTERVAL_MILLIS = 30_000L;

    private final JdbcTemplate jdbc;
    private final String table;
    private final String embedModel;
    private final int dim;
    private final int efSearch;

    private final AtomicLong nextProbeAt = new AtomicLong(0L);
    private volatile boolean healthy;

    /**
     * @param dim         期望向量维度，与 {@code vector(1024)} 声明一致
     * @param jdbc JDBC 模板（PG 专用，连接池独立且小）
     * @param schema PG schema 名（`vector_store`，会做标识符白名单校验）
     * @param embedModel 向量模型标识（与 PG 里的 `embed_model` 同值，不同模型的向量不可比较）
     * @param efSearch HNSW 查询期 ef_search（越大越准越慢）
     */
    public PgVectorStore(JdbcTemplate jdbc, String schema, String embedModel, int dim, int efSearch) {
        if (schema == null || !SCHEMA_PATTERN.matcher(schema).matches()) {
            throw new IllegalArgumentException(
                    "ai.kb.vector.pg.schema 只能是 [a-z_][a-z0-9_]*（当前：" + schema + "）");
        }
        if (dim <= 0) {
            throw new IllegalArgumentException("ai.kb.embed.dim 必须为正数：" + dim);
        }
        this.jdbc = jdbc;
        this.table = schema + ".kb_chunk_vec";
        this.embedModel = embedModel;
        this.dim = dim;
        this.efSearch = Math.max(efSearch, 1);
    }

    @Override
    /** {@inheritDoc} */
    /**
     * 探测 PG 是否可用。结果缓存 30 秒：PG 挂掉时不要让每次检索都等一次连接超时。
     * @return 探测语句成功返回 true
     */
    public boolean available() {
        long now = System.currentTimeMillis();
        long due = nextProbeAt.get();
        if (now < due) {
            return healthy;
        }
        if (!nextProbeAt.compareAndSet(due, now + PROBE_INTERVAL_MILLIS)) {
            // 别的线程已经在探测，本次沿用上次结论，不排队
            return healthy;
        }
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            if (!healthy) {
                log.info("知识库向量库可用：{}（模型 {}，维度 {}）", table, embedModel, dim);
            }
            healthy = true;
        } catch (RuntimeException ex) {
            if (healthy) {
                log.warn("知识库向量库不可用，检索将返回空结果：{}", ex.getMessage());
            } else {
                log.debug("知识库向量库仍不可用：{}", ex.getMessage());
            }
            healthy = false;
        }
        return healthy;
    }

    @Override
    /** {@inheritDoc} */
    /**
     * 批量写入向量。用 {@code ON CONFLICT (chunk_id, embed_model) DO UPDATE} 实现幂等：
     * 同一个块重跑索引时覆盖而不是报错，管道因此可以安全重放。
     * @param model 向量模型编码（同一块的向量只对同一模型有意义）
     * @param rows 数据库返回行（列名已由 `@Select` 别名对齐到字段）
     */
    public void upsertAll(String model, List<KbVector> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        requireModel(model);
        List<Object[]> batchArgs = new ArrayList<>(rows.size());
        for (KbVector row : rows) {
            requireDim(row.embedding(), "写入");
            batchArgs.add(new Object[] {
                    row.chunkId(), model, row.docId(), row.docVersion(), row.category(),
                    literal(row.embedding())
            });
        }
        String sql = "INSERT INTO " + table
                + " (chunk_id, embed_model, doc_id, doc_version, category, embedding)"
                + " VALUES (?, ?, ?, ?, ?, CAST(? AS vector))"
                + " ON CONFLICT (chunk_id, embed_model) DO UPDATE"
                + " SET doc_id = EXCLUDED.doc_id,"
                + "     doc_version = EXCLUDED.doc_version,"
                + "     category = EXCLUDED.category,"
                + "     embedding = EXCLUDED.embedding";
        int[] affected = jdbc.batchUpdate(sql, batchArgs);
        log.debug("写入向量 {} 条（模型 {}）", affected.length, model);
    }

    @Override
    /**
     * {@inheritDoc}
     * @param docId 文档 ID（`kb_doc.id`）
     */
    public int deleteByDoc(long docId) {
        int deleted = jdbc.update("DELETE FROM " + table + " WHERE doc_id = ?", docId);
        if (deleted > 0) {
            log.debug("按文档清理向量：docId={} 删除 {} 条", docId, deleted);
        }
        return deleted;
    }

    @Override
    /**
     * {@inheritDoc}
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 版本号（`kb_doc_version.doc_version`）
     */
    public int deleteByDocVersion(long docId, int docVersion) {
        int deleted = jdbc.update("DELETE FROM " + table + " WHERE doc_id = ? AND doc_version = ?",
                docId, docVersion);
        if (deleted > 0) {
            log.debug("按版本清理向量：docId={} version={} 删除 {} 条", docId, docVersion, deleted);
        }
        return deleted;
    }

    @Override
    /**
     * {@inheritDoc}
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 版本号（`kb_doc_version.doc_version`）
     * @param embedModel 向量模型标识（只清这个模型的向量，不碰其它模型）
     * @param keepChunkIds 需要保留的块 ID（重切后仍然存在的块）
     */
    public int deleteByDocVersionExcept(long docId, int docVersion, String embedModel,
                                        Collection<Long> keepChunkIds) {
        if (keepChunkIds == null || keepChunkIds.isEmpty()) {
            int deleted = jdbc.update("DELETE FROM " + table
                    + " WHERE doc_id = ? AND doc_version = ? AND embed_model = ?", docId, docVersion, embedModel);
            if (deleted > 0) {
                log.debug("按版本清理向量：docId={} version={} model={} 删除 {} 条",
                        docId, docVersion, embedModel, deleted);
            }
            return deleted;
        }
        StringBuilder sql = new StringBuilder("DELETE FROM ").append(table)
                .append(" WHERE doc_id = ? AND doc_version = ? AND embed_model = ? AND chunk_id NOT IN (");
        List<Object> args = new ArrayList<>(keepChunkIds.size() + 3);
        args.add(docId);
        args.add(docVersion);
        args.add(embedModel);
        boolean first = true;
        for (Long chunkId : keepChunkIds) {
            if (!first) {
                sql.append(", ");
            }
            sql.append('?');
            args.add(chunkId);
            first = false;
        }
        sql.append(')');
        int deleted = jdbc.update(sql.toString(), args.toArray());
        if (deleted > 0) {
            log.debug("清理重切后的孤儿向量：docId={} version={} model={} 保留 {} 条，删除 {} 条",
                    docId, docVersion, embedModel, keepChunkIds.size(), deleted);
        }
        return deleted;
    }
    @Override
    /** {@inheritDoc} */
    /**
     * 近邻查询：{@code 1 - (embedding <=> ?)} 作为余弦相似度，按距离升序取 limit 条。
     * <p>每次先 {@code set_config('hnsw.ef_search', ...)}：连接来自池子，
     * 会话级参数不设就可能是别人的值。异常一律吞掉返回空列表并标记不健康——
     * 检索失败应当是"查不到"，而不是让整轮对话 500。</p>
     * @return 命中列表（按相似度降序）；PG 不可用时为空列表
     * @param query 检索问句或 SQL 条件（按方法说明）
     */
    public List<KbVectorHit> search(KbVectorQuery query) {
        if (query == null) {
            return List.of();
        }
        requireModel(query.embedModel());
        requireDim(query.embedding(), "检索");
        if (!available()) {
            return List.of();
        }
        try {
            // 会话级参数：池化连接会被复用，所以每条检索前显式设一次
            jdbc.queryForObject("SELECT set_config('hnsw.ef_search', ?, false)",
                    String.class, String.valueOf(efSearch));

            String literal = literal(query.embedding());
            StringBuilder sql = new StringBuilder()
                    .append("SELECT chunk_id, doc_id, doc_version, category,")
                    .append("       1 - (embedding <=> CAST(? AS vector)) AS score")
                    .append("  FROM ").append(table)
                    .append(" WHERE embed_model = ?");
            List<Object> args = new ArrayList<>();
            args.add(literal);
            args.add(query.embedModel());
            if (query.filtersByCategory()) {
                sql.append(" AND category IN (");
                boolean first = true;
                for (String category : query.categories()) {
                    if (!first) {
                        sql.append(", ");
                    }
                    sql.append('?');
                    args.add(category);
                    first = false;
                }
                sql.append(')');
            }
            sql.append(" ORDER BY embedding <=> CAST(? AS vector) LIMIT ?");
            args.add(literal);
            args.add(query.limit());

            return jdbc.query(sql.toString(), (rs, rowNum) -> new KbVectorHit(
                    rs.getLong("chunk_id"),
                    rs.getLong("doc_id"),
                    rs.getInt("doc_version"),
                    rs.getString("category"),
                    rs.getDouble("score")), args.toArray());
        } catch (RuntimeException ex) {
            // 检索出错一律当"没查到"：调用方据此回答"知识库未收录"，绝不允许退化到模型内部知识
            log.warn("知识库向量检索失败，按未命中处理：{}", ex.getMessage());
            healthy = false;
            nextProbeAt.set(0L);
            return List.of();
        }
    }

    private void requireModel(String model) {
        if (model == null || !model.equals(embedModel)) {
            throw new IllegalArgumentException(
                    "向量模型不匹配：store 配置为 " + embedModel + "，本次为 " + model
                            + "（不同模型产生的向量不可比较）");
        }
    }

    private void requireDim(float[] embedding, String action) {
        if (embedding.length != dim) {
            throw new IllegalArgumentException(
                    "向量维度不匹配：" + action + "时为 " + embedding.length + "，配置为 " + dim);
        }
    }

    /**
     * float[] → pgvector 文本字面量 {@code [0.1,0.2,...]}。
     *
     * <p>不用 {@code Arrays.toString}：它会输出 {@code 0.1, 0.2}（带空格）并且对
     * NaN/Infinity 照写不误，而 PG 的 vector 只接受有限数。</p>
     */
    static String literal(float[] embedding) {
        StringBuilder sb = new StringBuilder(embedding.length * 9 + 2).append('[');
        for (int i = 0; i < embedding.length; i++) {
            float v = embedding[i];
            if (!Float.isFinite(v)) {
                throw new IllegalArgumentException("向量第 " + i + " 维不是有限数：" + v);
            }
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v);
        }
        return sb.append(']').toString();
    }
}
