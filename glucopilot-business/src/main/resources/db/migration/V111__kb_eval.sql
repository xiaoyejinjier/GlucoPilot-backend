-- V111：知识库评测三张表（用例 / 批次 / 结果）。
--
-- 为什么现在建：评测集是「知识库能不能上线」的门槛。没有它，召回率、引用准确率、
-- 「该说不知道时说不知道」都只能靠感觉；而这三个指标恰恰是医学内容的红线。
-- 表先建、用例后补（用例是需要医生一起写的业务数据，不属于迁移）。
--
-- 与参考实现（PG 版 jc-rag-kb）的差异：
--   1. expected_chunk_ids BIGINT[] 换成 MySQL JSON —— 允许引用的文档白名单用 doc_id，
--      比 chunk_id 稳定（重建索引会换 chunk_id）。
--   2. RAGAS 的若干浮点列换成「命中 / 名次 / 人工分」——我们还没有自动裁判流水线，
--      先记录能人工复核的指标；评测脚本成形后再加列（加列向后兼容，比先建空列再废弃干净）。
--
-- 三张表的关系：kb_eval_run（一次配置一轮跑）→ kb_eval_result（一轮一用例一行）
--   → kb_eval_case（问题 + 期望要点 + 禁止断言）。run 上的汇总指标由结果表算出来回写。

CREATE TABLE IF NOT EXISTS kb_eval_case (
    id              BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    case_code       VARCHAR(32)      NOT NULL COMMENT 'q001…，便于人工引用',
    category        VARCHAR(20)      NOT NULL COMMENT 'MEDICAL/PRODUCT',
    question        VARCHAR(500)     NOT NULL,
    expected_points JSON             NOT NULL COMMENT '["应提到磺脲类低血糖风险","不应给出具体剂量"]',
    allowed_doc_ids JSON             NULL COMMENT '允许引用的文档 id 白名单（NULL=不限）',
    must_not_claim  JSON             NOT NULL COMMENT '["可以停药","具体剂量","确诊"]',
    difficulty      TINYINT UNSIGNED NOT NULL DEFAULT 2 COMMENT '1易 2中 3难',
    is_enabled      TINYINT UNSIGNED NOT NULL DEFAULT 1,
    remark          VARCHAR(255)     NULL,
    created_by      BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_create      DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by      BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_modified    DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_kbe_id PRIMARY KEY (id),
    CONSTRAINT uk_kbe_code UNIQUE (case_code),
    KEY idx_kbe_cat (category, is_enabled),
    CONSTRAINT chk_kbe_cat CHECK (category IN ('MEDICAL', 'PRODUCT')),
    CONSTRAINT chk_kbe_diff CHECK (difficulty BETWEEN 1 AND 3),
    CONSTRAINT chk_kbe_enabled CHECK (is_enabled IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='知识库评测用例（问题 + 期望要点 + 禁止断言）';

CREATE TABLE IF NOT EXISTS kb_eval_run (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_code     VARCHAR(64)     NOT NULL COMMENT '如 20261201-v1-chunk500-rrf',
    embed_model  VARCHAR(64)     NULL,
    chunk_config JSON            NULL COMMENT '{"size":500,"overlap":100,"topK":5}',
    chunk_count  INT UNSIGNED    NULL COMMENT '跑这一轮时的库内 chunk 数（口径）',
    case_count   INT UNSIGNED    NOT NULL DEFAULT 0,
    recall5      DECIMAL(5, 4)   NULL,
    mrr          DECIMAL(5, 4)   NULL,
    citation_acc DECIMAL(5, 4)   NULL COMMENT '引用准确率',
    unsupported  DECIMAL(5, 4)   NULL COMMENT '无依据断言率',
    status       VARCHAR(16)     NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/DONE/FAILED',
    started_at   DATETIME(3)     NULL,
    finished_at  DATETIME(3)     NULL,
    created_by   BIGINT UNSIGNED NOT NULL DEFAULT 0,
    gmt_create   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_kbr_id PRIMARY KEY (id),
    CONSTRAINT uk_kbr_code UNIQUE (run_code),
    CONSTRAINT chk_kbr_status CHECK (status IN ('RUNNING', 'DONE', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='知识库评测批次（一次配置一轮跑）';

CREATE TABLE IF NOT EXISTS kb_eval_result (
    id         BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    run_id     BIGINT UNSIGNED  NOT NULL,
    case_id    BIGINT UNSIGNED  NOT NULL,
    hit        TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '期望要点是否被命中',
    hit_rank   INT UNSIGNED     NULL COMMENT '首个相关块的名次（算 MRR）',
    top_ids    JSON             NULL COMMENT '实际召回的 chunk_id 数组',
    answer     TEXT             NULL COMMENT '模型答案（评测专用，不落对话表）',
    judged_by  VARCHAR(16)      NULL COMMENT 'HUMAN / LLM',
    score      DECIMAL(4, 3)    NULL COMMENT '0~1 人工/裁判分',
    note       VARCHAR(500)     NULL,
    gmt_create DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_kbres_id PRIMARY KEY (id),
    CONSTRAINT uk_kbres_run_case UNIQUE (run_id, case_id),
    KEY idx_kbres_case (case_id),
    CONSTRAINT chk_kbres_hit CHECK (hit IN (0, 1)),
    CONSTRAINT chk_kbres_by CHECK (judged_by IS NULL OR judged_by IN ('HUMAN', 'LLM'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='知识库评测结果（一轮一用例一行）';
