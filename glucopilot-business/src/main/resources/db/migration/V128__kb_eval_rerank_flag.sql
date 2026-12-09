-- 知识库评测：把「这一轮有没有开重排、候选几条」记进批次。
--
-- 为什么必须记：重排是最贵的一个旋钮（每题 +1~2 秒、+2k 输入 token），
-- 也是收益最明显的一个（MRR 0.9120 → 0.9676）。但它的效果会与模型自身的不确定性混在一起：
-- 同一套配置连跑两轮，MRR 本身就会浮动 0.02~0.03。不知道「这轮开没开重排」，
-- 这两个数字就无法归因——想对比开关效果，只能靠人记得当时改过配置。
--
-- 为什么用可空列而不是 NOT NULL DEFAULT 0：
-- V128 之前的历史批次没人记录过这件事，填 0 等于断言"当时没开"，是编造数据；
-- 留着 NULL 才能在页面上如实显示"—（未知）"。
--
-- 老数据不做回填：2026-12-07 之前没有重排，之后默认开启，但中间那几轮的 jar 与配置
-- 已经无法还原，宁可显示未知。

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'rerank_enabled'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_run ADD COLUMN rerank_enabled TINYINT NULL COMMENT ''本轮是否开启重排：1 开 / 0 关 / NULL 未知（V128 之前的历史批次）'' AFTER top_k',
    'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'rerank_candidates'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_run ADD COLUMN rerank_candidates INT NULL COMMENT ''送进重排提示词的候选条数（关重排时为 NULL）'' AFTER rerank_enabled',
    'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
