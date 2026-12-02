-- V108：知识库索引任务表 kb_index_task（批次层状态机 + 补扫真相源 + 重试凭证）。
--
-- 为什么有 MQ 还要这张表（四个真会踩的）：
--   1. 发消息与 DB 提交不能同时成功：发布是 MySQL 事务，投递在其后；中间崩了 → 文档 PUBLISHED
--      但没有索引任务。反过来（先投后提交）更糟：会索引一个还没提交的版本。这个 gap 只能靠
--      「表里留痕 + 定时扫」补。
--   2. 消息会丢：DLQ 里也可能是永久失败，需要人看；「哪几篇没索引成功」必须一条 SQL 查出来。
--   3. 消费者崩溃时消息是 unacked：RabbitMQ 要等连接断开才重投，可能几分钟；
--      表里的 RUNNING + lease_until 60 秒就能回收。
--   4. 可观测：运营问「这篇为什么搜不到」，答案在 status + error_code + error_msg 里，
--      不在 MQ 控制台。
-- 分工：**DB 是状态，MQ 是触发器**（与社区审核、记忆抽取同一套架构）。
--
-- 状态机：
--   PENDING ──claim──▶ RUNNING ──成功──▶ SUCCESS
--      ▲                 │
--      │                 ├── 可重试失败（attempt < max_attempt）──▶ PENDING（attempt+1）
--      └─────────────────┴── 不可重试 / 超次数 ──▶ FAILED
--                        └── 发现文档已改版 ──▶ CANCELLED
--
-- 与 kb_chunk.vector_state 的分工（两层都要）：
--   任务表 = 批次层（一次「重建这篇文档」= 一行）；vector_state = 块层（这一块写没写进 PG）。
--   两层都留是为了省钱（整批成功才置 READY，失败重试只补失败块，不重复付 embedding 费用）
--   与定位（后台能说「卡在第几块」）。
--
-- 保留策略（应用层清理任务实现）：SUCCESS/CANCELLED 30 天后物理删；PENDING/FAILED 永不自动删
--   ——它们是待办，删了等于把问题藏起来。

CREATE TABLE IF NOT EXISTS kb_index_task (
    id           BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    doc_id       BIGINT UNSIGNED  NOT NULL,
    doc_version  INT UNSIGNED     NOT NULL COMMENT '任务针对哪一版；开工前比对，不等则 CANCELLED',
    task_type    VARCHAR(16)      NOT NULL DEFAULT 'INDEX' COMMENT 'INDEX/REINDEX/PURGE',
    status       VARCHAR(16)      NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/SUCCESS/FAILED/CANCELLED',
    attempt      TINYINT UNSIGNED NOT NULL DEFAULT 0,
    max_attempt  TINYINT UNSIGNED NOT NULL DEFAULT 3,
    error_code   VARCHAR(64)      NULL COMMENT 'EMBED_TIMEOUT/EMBED_QUOTA/PG_DOWN/CHUNK_TOO_LONG…（可聚合）',
    error_msg    VARCHAR(500)     NULL COMMENT '给人看的原因（截断 500）',
    lease_owner  VARCHAR(64)      NULL COMMENT '实例标识，僵尸回收用',
    lease_until  DATETIME(3)      NULL,
    started_at   DATETIME(3)      NULL,
    finished_at  DATETIME(3)      NULL,
    created_by   BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '触发者：运营 / 补扫 / 换模型全量重建',
    gmt_create   DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    gmt_modified DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_kbi_id PRIMARY KEY (id),
    KEY idx_kbi_status (status, gmt_create),
    KEY idx_kbi_doc (doc_id, doc_version),
    CONSTRAINT chk_kbi_type CHECK (task_type IN ('INDEX', 'REINDEX', 'PURGE')),
    CONSTRAINT chk_kbi_status CHECK (status IN ('PENDING', 'RUNNING', 'SUCCESS', 'FAILED', 'CANCELLED')),
    CONSTRAINT chk_kbi_attempt CHECK (attempt >= 0 AND max_attempt >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='知识库索引任务（JobReconcileSource；与 glucopilot.job 配合，DB 是状态、MQ 是触发器）';
