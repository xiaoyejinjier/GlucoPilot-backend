-- V109：知识库检索审计 kb_query_log + 回答反馈 kb_feedback。
--
-- 两张表都与「检索准不准」有关，但一个是机器视角、一个是用户视角，所以分开放：
--   kb_query_log 回答「这次为什么没答/答得准不准」：双路各召回几条、融合后留了哪些、阈值多少、
--                降级原因、耗时。只追加，不更新。
--   kb_feedback  回答「用户觉得这个回答有没有用」。一人一条（可改判 => UPDATE）。
--
-- 与 ai_call_log 的分工：ai_call_log 回答「花了多少 token」，kb_query_log 回答「检索质量」。
-- **两者都只存元数据，不存命中的正文**（正文只在 kb_chunk；引用列表只存 chunk_id）。
--
-- kb_feedback 本次只建表、空跑（决策 D6）：不写接口、不露入口、检索链路不加任何查询。
-- 空跑期间表为空、后台显示「暂无反馈」。**没有入口时不要放灰按钮**——那等于告诉用户功能坏了。
--
-- 不建 kb_chat_session / kb_chat_message：对话已复用 chat_session / chat_message，
-- 引用列表落在 kb_query_log.selected_ids，不给主表加列，也不把医学标题写进用户消息。

CREATE TABLE IF NOT EXISTS kb_query_log (
    id              BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    user_id         BIGINT UNSIGNED  NULL COMMENT '系统触发（如定时体检）为空',
    session_id      BIGINT UNSIGNED  NULL,
    message_id      BIGINT UNSIGNED  NULL COMMENT '触发本次检索的用户消息 id',
    raw_query       VARCHAR(500)     NOT NULL COMMENT '用户原话（截断到 500）',
    rewritten_query VARCHAR(500)     NULL COMMENT '指代消解后的查询（与 raw 相同则不写）',
    category        VARCHAR(20)      NULL COMMENT '检索时指定的类目过滤',
    lexical_hits    INT UNSIGNED     NOT NULL DEFAULT 0,
    vector_hits     INT UNSIGNED     NOT NULL DEFAULT 0,
    fused_ids       JSON             NULL COMMENT '融合后的 chunk_id 数组（≤20）',
    selected_ids    JSON             NULL COMMENT '最终给模型的 chunk_id 数组（≤5）',
    top_score       DECIMAL(5, 4)    NULL COMMENT '最高分（RRF 分或余弦分，看 mode）',
    threshold       DECIMAL(5, 4)    NULL COMMENT '当时阈值，用于解释「为什么没答」',
    degraded        VARCHAR(16)      NULL COMMENT 'NULL/VECTOR_DOWN/LEXICAL_DOWN/EMPTY',
    hit             TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '1=有命中并注入',
    latency_ms      INT UNSIGNED     NULL,
    gmt_create      DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_kbq_id PRIMARY KEY (id),
    KEY idx_kbq_user_time (user_id, gmt_create),
    KEY idx_kbq_time (gmt_create),
    CONSTRAINT chk_kbq_hit CHECK (hit IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='知识库检索审计（只追加；90 天保留，由清理任务分批删除）';

CREATE TABLE IF NOT EXISTS kb_feedback (
    id           BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    message_id   BIGINT UNSIGNED  NOT NULL COMMENT '被评价的助手消息（chat_message.id）',
    user_id      BIGINT UNSIGNED  NOT NULL,
    verdict      TINYINT          NOT NULL COMMENT '1 有用 / -1 无用',
    comment      VARCHAR(500)     NULL,
    created_by   BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_create   DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by   BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_modified DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_kbf_id PRIMARY KEY (id),
    CONSTRAINT uk_kbf_msg_user UNIQUE (message_id, user_id),
    KEY idx_kbf_user_time (user_id, gmt_create),
    CONSTRAINT chk_kbf_verdict CHECK (verdict IN (-1, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='知识库回答反馈（一人一条，可改判 => UPDATE；本次只建表空跑）';
