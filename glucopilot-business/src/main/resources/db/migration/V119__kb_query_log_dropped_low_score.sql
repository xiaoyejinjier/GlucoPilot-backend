-- V119：检索审计补一列「被相关性下限筛掉的候选条数」
--
-- 为什么需要这一列（真机错例，2026-12-03）：
--   库里只有一篇《二甲双胍用药说明》时，拿「睡眠呼吸暂停和血糖有关系吗」去查，
--   词法与向量两路都"凑满 top-k"（lex=1 vec=5），最后把 2 块二甲双胍的内容注入了上下文。
--   模型看到"检索有结果"，就把不沾边的原文当依据用了。
--
--   收紧相关性下限之后，这种查询会变成 hit=0，但 hit=0 有两种完全不同的成因：
--     a) 库里确实没有 —— 该补内容（运营的事）
--     b) 召回了但都不相关 —— 该调阈值或上 reranker（工程的事）
--   不把 b 单独计数，就只能靠人工翻日志猜，会一直往错的方向补文档。
--
--   注意：本列记的是"过了下架/有效期校验、但没过相关性下限"的条数，
--   因此 dropped_low_score > 0 且 hit = 0 就是 (b)，而两者都为 0 才是 (a)。

SET @exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE()
                   AND TABLE_NAME = 'kb_query_log'
                   AND COLUMN_NAME = 'dropped_low_score');
SET @ddl := IF(@exists = 0,
    'ALTER TABLE kb_query_log ADD COLUMN dropped_low_score TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT ''被相关性下限筛掉的候选条数（>0 且 hit=0 表示"召回到了但都不相关"）'' AFTER hit',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
