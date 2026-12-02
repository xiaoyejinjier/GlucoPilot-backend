-- 知识库向量索引表（PostgreSQL + pgvector）
--
-- 定位：**派生数据**，不是真相源。任何一行都能由 MySQL 的 `kb_doc_version` 原文重新算出来。
-- 因此本表刻意只放「检索需要的最小集合」：块 id、模型、文档 id 与版本、类目、向量。
-- 不放正文、不放审核状态、不放全文索引 —— 检索命中后回 MySQL 取正文并复核状态（见
-- `AI-知识库数据库设计.md` §7 与 `AI-知识库离线索引管道实现.md` §4.4）。
--
-- 执行方式：**不走 Flyway**（PG 与 MySQL 不是同一个库，Flyway 一条链跨不了两库）。
--   容器内（local 连接是 trust，无需口令）：
--     docker exec -i p10-postgresql psql -U glucopilot_vector_app -d glucopilot_vector -v ON_ERROR_STOP=1 -f -
--   本文件可以重复执行（IF NOT EXISTS）。
--
-- 关键约束说明：
--   1) `embedding vector(1024)` 已经把维度钉死 —— 不再单存一列 `dim`，避免"两个真相源"。
--      换模型/换维度 = 全量重建（`kb_chunk.vector_state` 回到 PENDING），不是原地改列。
--   2) 主键 (chunk_id, embed_model)：同一条块允许在库里保留上一代模型的向量，
--      但**查询必须带 embed_model**，不同模型的向量永远不能同场比较。
--   3) 同一时刻线上应只有一个 `embed_model` 有数据（切换模型的流程是"先删旧行再重建"），
--      否则 HNSW 索引里会混入不同语义空间的向量，近邻结果无意义。
--   4) 表位于 `vector_store` schema（该 schema 归应用角色所有）；扩展 `vector` 装在 `public`。
--      应用连接要么写全限定名，要么 `currentSchema=vector_store`。

--
-- 关于 schema：`vector_store` 由部署时创建、归属应用角色 `glucopilot_vector_app`。
-- 这里**不能写 `CREATE SCHEMA IF NOT EXISTS`**：PG 会先校验数据库级 CREATE 权限，
-- 而应用角色只有 CONNECT（`has_database_privilege(..., 'CREATE') = false`），
-- 即使 schema 已存在也会直接 `ERROR: permission denied for database`。
-- 所以只在"缺 schema"时报一条能看懂的错误，提示去用管理员建。
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'vector_store') THEN
        RAISE EXCEPTION 'schema vector_store 不存在：请以管理员执行 CREATE SCHEMA vector_store AUTHORIZATION glucopilot_vector_app;';
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS vector_store.kb_chunk_vec (
    chunk_id    BIGINT       NOT NULL,
    embed_model VARCHAR(64)  NOT NULL,
    doc_id      BIGINT       NOT NULL,
    doc_version INTEGER      NOT NULL,
    category    VARCHAR(16)  NOT NULL,
    embedding   vector(1024) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT pk_kbcv PRIMARY KEY (chunk_id, embed_model),
    CONSTRAINT chk_kbcv_category CHECK (category IN ('MEDICAL', 'PRODUCT'))
);

COMMENT ON TABLE  vector_store.kb_chunk_vec IS '知识库块向量（派生数据，可由 MySQL 重建；不含正文与审核状态）';
COMMENT ON COLUMN vector_store.kb_chunk_vec.chunk_id    IS '对应 MySQL kb_chunk.id；与 embed_model 组成主键';
COMMENT ON COLUMN vector_store.kb_chunk_vec.embed_model IS '生成向量的模型；不同模型的向量不可比较，查询必须带上它';
COMMENT ON COLUMN vector_store.kb_chunk_vec.doc_id      IS '对应 kb_doc.id；下架时按它 DELETE，回源校验也按它查';
COMMENT ON COLUMN vector_store.kb_chunk_vec.doc_version IS '对应 kb_doc_version.doc_version；用于识别"向量来自旧版本"';
COMMENT ON COLUMN vector_store.kb_chunk_vec.category    IS '冗余的过滤列（MEDICAL/PRODUCT），省一次回源才用得上的往返';
COMMENT ON COLUMN vector_store.kb_chunk_vec.embedding   IS '1024 维向量；维度写死在列类型里，换维度必须重建表';
COMMENT ON COLUMN vector_store.kb_chunk_vec.created_at  IS '写入时间；排查"向量是否被重算过"用';

-- 下架清场、回源校验、按文档重建：都按 doc_id 走
CREATE INDEX IF NOT EXISTS idx_kbcv_doc ON vector_store.kb_chunk_vec (doc_id);

-- 预过滤（WHERE embed_model = ? AND category = ?）走组合索引；真正排序仍由 HNSW 负责
CREATE INDEX IF NOT EXISTS idx_kbcv_model_category ON vector_store.kb_chunk_vec (embed_model, category);

-- HNSW：余弦距离，m/ef_construction 与 pgvector 官方建议中值一致（1e3~1e4 规模足够）
-- 注意：HNSW 是"近似"索引，过滤条件会造成掉点；我们靠"回 MySQL 复核"兜住正确性，不靠索引兜
CREATE INDEX IF NOT EXISTS idx_kbcv_emb ON vector_store.kb_chunk_vec
    USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64);
