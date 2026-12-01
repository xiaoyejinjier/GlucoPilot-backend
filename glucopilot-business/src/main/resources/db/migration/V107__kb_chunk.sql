-- V107：知识库分块表 kb_chunk（正文唯一存放处 + 词法索引宿主）。
--
-- 为什么正文放在 MySQL 而不是 PG：MySQL 是真相库，pgvector 只是「向量索引」。
-- 检索链路是「MySQL 词法召回 + PG 向量召回 → 融合 → 回 MySQL 取正文并校验状态」，
-- 所以正文（以及 ngram 全文索引）必须在 MySQL；PG 那边只存 (chunk_id, embed_model, vector)。
--
-- 为什么不设 is_deleted：分块是「文档的派生物」，生命周期由 doc_id 决定。
-- 旧版本的块置 chunk_state='SUPERSEDED' 留档（引用不破链），文档真要删除时按 doc_id 级联清。
-- 这与 ai_call_log 的「无逻辑删除」是同一口径，写在这里免得后人以为是漏了。
--
-- 关键列：
--   content_hash  本块正文 sha256（含前置标题路径），是「增量复用 chunk_id」的稳定键：
--                 文档改一段，只有那一段的 hash 变，其余块 id 与向量都能原地保留。
--   vector_state  PENDING/READY/FAILED —— MySQL 有、PG 还没有的分辨位。
--                 JobReconciler 扫这一列 + kb_index_task 找出「该重建却没建成」的块。
--   strategy      切片策略（SECTION/SLIDE/TABLE/CODE），排障与评测要按策略分组看。
--   block_from/block_to/page_from/page_to  溯源到 ParsedDocument.blocks 下标与 PDF 页区间；
--                 刻意不存单个 page_num（跨页块的真实页区间是两列）。
--   FULLTEXT ... WITH PARSER ngram  中文二元分词，ngram_token_size=2 是实例级配置（已确认）。
--
-- H2（单测）不支持 WITH PARSER ngram：需要 KB 表的用例请自建精简 DDL（参照 CommunityTestSchema），
-- 不要指望这份文件能在 H2 上原样跑通。

CREATE TABLE IF NOT EXISTS kb_chunk (
    id             BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    doc_id         BIGINT UNSIGNED  NOT NULL,
    doc_version    INT UNSIGNED     NOT NULL COMMENT '对应 kb_doc_version.doc_version',
    chunk_index    INT UNSIGNED     NOT NULL COMMENT '文内顺序（0 基），引用面包屑用',
    heading_path   VARCHAR(500)     NULL COMMENT '如：3.2 用药注意 > 3.2.1 磺脲类',
    content        TEXT             NOT NULL COMMENT '分块正文（含前置标题路径）',
    content_hash   CHAR(64)         NOT NULL COMMENT '本块 sha256：增量 diff 的稳定键',
    token_estimate INT UNSIGNED     NOT NULL DEFAULT 0,
    edited         TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '该块是否被人工改过（溯源用）',
    char_count     INT UNSIGNED     NOT NULL DEFAULT 0 COMMENT '字符数（与 token 估算对照，发现 tokenizer 偏差）',
    strategy       VARCHAR(12)      NOT NULL DEFAULT 'SLIDE' COMMENT 'SECTION/SLIDE/TABLE/CODE',
    block_from     INT UNSIGNED     NOT NULL DEFAULT 0 COMMENT '起始块下标（ParsedDocument.blocks）',
    block_to       INT UNSIGNED     NOT NULL DEFAULT 0 COMMENT '结束块下标（含）',
    page_from      INT UNSIGNED     NULL COMMENT 'PDF 起页；非 PDF 为 NULL',
    page_to        INT UNSIGNED     NULL COMMENT 'PDF 止页；跨页块 page_from < page_to',
    chunk_state    VARCHAR(16)      NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / SUPERSEDED（旧版本块留档，不删）',
    vector_state   VARCHAR(16)      NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/READY/FAILED：PG 侧是否已写入',
    embed_model    VARCHAR(64)      NULL COMMENT '生成向量的模型编码（换模型=全量重算）',
    gmt_create     DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    gmt_modified   DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_kbc_id PRIMARY KEY (id),
    CONSTRAINT uk_kbc_doc_ver_idx UNIQUE (doc_id, doc_version, chunk_index),
    KEY idx_kbc_doc_hash (doc_id, content_hash),
    KEY idx_kbc_state (chunk_state, vector_state),
    FULLTEXT KEY ft_kbc_content (content) WITH PARSER ngram,
    CONSTRAINT chk_kbc_state CHECK (chunk_state IN ('ACTIVE', 'SUPERSEDED')),
    CONSTRAINT chk_kbc_vec_state CHECK (vector_state IN ('PENDING', 'READY', 'FAILED')),
    CONSTRAINT chk_kbc_strategy CHECK (strategy IN ('SECTION', 'SLIDE', 'TABLE', 'CODE')),
    CONSTRAINT chk_kbc_edited CHECK (edited IN (0, 1)),
    CONSTRAINT chk_kbc_page CHECK (page_to IS NULL OR page_from IS NULL OR page_to >= page_from),
    CONSTRAINT chk_kbc_block CHECK (block_to >= block_from)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='知识库分块（正文唯一存放处；ngram 全文索引供词法召回；派生物无逻辑删除）';
