-- V106：知识库文档版本表 kb_doc_version（内容 + 审核状态 + 有效期）。
--
-- 一个 kb_doc 有多个版本，同一时刻最多一个 PUBLISHED —— 由应用层保证并加部分索引
-- 无法表达（MySQL 无 filtered index），所以用「状态 + 版本号」+ 业务校验守住。
--
-- 关键设计点：
--   1. doc_version 与「重建索引」解耦。换 embedding 模型是全库重建，不该让 100 篇文档的
--      内容版本一起 +1；重建只动 kb_index_task 与 kb_chunk.vector_state。
--   2. effective_to 是「医学内容会过期」的落点：检索条件是
--      effective_to IS NULL OR effective_to > NOW(3)，过期自动退出，不需要人工下架。
--   3. chk_kbdv_review 保证「PUBLISHED 必有发布时间」，否则检索排序的次级依据会断。
--   4. parsed_revision / parsed_at / parsed_by / edited（决策 D9–D14）：
--      解析与人工修订都推进解析修订号，与内容版本号正交 —— 修错别字不需要重新审核内容版本，
--      但必须能说清「这次线上正文是哪次解析的结果」。
--   5. app_version_label 只做展示（决策 D5：说明书永远给最新版 + 一句兼容提示），
--      不参与检索过滤，所以不需要结构化拆成 min/max。
--
-- content_hash 是幂等键：同一份原文重复上传应被识别（应用层比对后走「复用版本」而不是新建）。

CREATE TABLE IF NOT EXISTS kb_doc_version (
    id                BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    doc_id            BIGINT UNSIGNED  NOT NULL,
    doc_version       INT UNSIGNED     NOT NULL COMMENT '内容版本，从 1 递增；同一时刻最多一个 PUBLISHED',
    source_type       VARCHAR(20)      NOT NULL DEFAULT 'UPLOAD' COMMENT 'UPLOAD / MANUAL / URL',
    storage_key       VARCHAR(255)     NULL COMMENT 'MinIO 对象 key；MANUAL/URL 可空',
    file_type         VARCHAR(16)      NULL COMMENT 'pdf/docx/md/txt',
    file_size         BIGINT UNSIGNED  NULL COMMENT '字节数',
    content_hash      CHAR(64)         NOT NULL COMMENT '原文 sha256：同文档去重 + 幂等键',
    chunk_count       INT UNSIGNED     NOT NULL DEFAULT 0 COMMENT '本版本分块数（索引完成后回写）',
    token_count       INT UNSIGNED     NOT NULL DEFAULT 0 COMMENT '本版本 token 估算合计',
    review_state      VARCHAR(20)      NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/IN_REVIEW/PUBLISHED/ARCHIVED',
    submitted_by      BIGINT UNSIGNED  NULL COMMENT '提交审阅的运营账号（用于「提交人≠审阅人」校验）',
    submitted_at      DATETIME(3)      NULL,
    reviewed_by       BIGINT UNSIGNED  NULL COMMENT '审阅医生：consultation_doctor.user_id',
    reviewed_at       DATETIME(3)      NULL,
    reject_note       VARCHAR(500)     NULL COMMENT '驳回原因（回 DRAFT 时必填）',
    published_at      DATETIME(3)      NULL COMMENT '首次发布时间（检索排序的次级依据）',
    effective_from    DATETIME(3)      NULL COMMENT '生效时间（NULL=发布即生效）',
    effective_to      DATETIME(3)      NULL COMMENT '失效时间（NULL=长期；到期自动退出检索）',
    app_version_label VARCHAR(32)      NULL COMMENT '说明书专用：仅展示，如 2.3+（不参与检索过滤）',
    parsed_revision   INT UNSIGNED     NOT NULL DEFAULT 0 COMMENT '解析/人工修订号：每次重解析或块级编辑 +1',
    parsed_at         DATETIME(3)      NULL COMMENT '最近一次解析（含重解析）完成时间',
    parsed_by         BIGINT UNSIGNED  NULL COMMENT '触发最近一次解析的账号',
    edited            TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0 纯机器解析 / 1 含人工修订（发布页需标注）',
    created_by        BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_create        DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by        BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_modified      DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_kbdv_id PRIMARY KEY (id),
    CONSTRAINT uk_kbdv_doc_ver UNIQUE (doc_id, doc_version),
    KEY idx_kbdv_state (review_state, effective_to),
    KEY idx_kbdv_doc (doc_id, gmt_create),
    CONSTRAINT chk_kbdv_state CHECK (review_state IN ('DRAFT', 'IN_REVIEW', 'PUBLISHED', 'ARCHIVED')),
    CONSTRAINT chk_kbdv_ver CHECK (doc_version >= 1),
    CONSTRAINT chk_kbdv_window CHECK (
        effective_to IS NULL OR effective_from IS NULL OR effective_to > effective_from
    ),
    CONSTRAINT chk_kbdv_review CHECK (review_state <> 'PUBLISHED' OR published_at IS NOT NULL),
    CONSTRAINT chk_kbdv_edited CHECK (edited IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='知识库文档版本（内容 + 审核状态 + 有效期；检索只认当前 PUBLISHED 版本）';
