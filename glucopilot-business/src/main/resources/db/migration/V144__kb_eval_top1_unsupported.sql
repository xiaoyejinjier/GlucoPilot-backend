-- 评测新增「首位越界率」列。
--
-- 起因：原本的 unsupported（"至少出现一个白名单外片段"的题占比）在 topK=5 + 每文档上限 2 条 +
-- 单文档白名单的配置下恒等于 100%：5 个片段里最多 2 个能来自白名单，剩下 3 个必然在名单外。
-- 于是这一列看起来像"检索很差"，实际是口径与配置不自洽。实测 run 14：recall=100%、mrr=0.97，
-- 但 unsupported=1.0、citation_acc=0.4167（正好等于 2/5 的结构性上限）。
--
-- 新增 top1_unsupported 只统计"返回的第一条是否在白名单外"，才是"引错"的真正信号；
-- 旧列保留不动（历史批次语义不变），页面上改名为「含越界片段率」并提示其结构性上限。

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'kb_eval_run'
       AND COLUMN_NAME = 'top1_unsupported'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_run ADD COLUMN top1_unsupported DECIMAL(5, 4) NULL COMMENT ''首位越界率：返回的第一条片段不在白名单内的题占比，只统计有白名单的题'' AFTER citation_acc',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
