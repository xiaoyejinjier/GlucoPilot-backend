-- V121：chat_context 增加 kb_passage 分片类型（8），并给 kb_query_log 记注入成本。
--
-- 背景：
--   知识库命中是以"工具结果"的形式进 prompt 的，装配阶段并不知道这一轮查过库。
--   所以 kb_passage 分片由 ChatContextRecorder 在落库时补一行——
--   它按 message_id 回查 kb_query_log，把"这一轮注入了几段、各多少 token"记进 chat_context。
--   chat_context 只存元数据（V28），这里依旧只记 kb_query_log.id + token，不记正文与标题。
--
-- 两件事：
--   1) chk_cc_type 原来只允许 1~6，扩到 8（7 预留给 health_profile，见架构文档 §12.3）；
--   2) kb_query_log 增加 injected_tokens：注入进 prompt 的估算 token 之和。
--      没有它，chat_context 那一行只能记个 0，成本归因就断了。
--
-- 幂等：约束先删后加（information_schema 判断），列用存储过程判断。

-- 1) 放宽 chk_cc_type
SET @has_cc_type := (
    SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA = DATABASE()
      AND TABLE_NAME = 'chat_context'
      AND CONSTRAINT_NAME = 'chk_cc_type'
);
SET @sql := IF(@has_cc_type > 0, 'ALTER TABLE chat_context DROP CHECK chk_cc_type', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql := 'ALTER TABLE chat_context ADD CONSTRAINT chk_cc_type CHECK (context_type IN (1, 2, 3, 4, 5, 6, 7, 8))';
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2) kb_query_log.injected_tokens
DROP PROCEDURE IF EXISTS add_column_if_missing_kb_query_log;

DELIMITER $$
CREATE PROCEDURE add_column_if_missing_kb_query_log()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'kb_query_log'
          AND COLUMN_NAME = 'injected_tokens'
    ) THEN
        ALTER TABLE kb_query_log
            ADD COLUMN injected_tokens INT UNSIGNED NULL
                COMMENT '注入进 prompt 的估算 token 之和（chat_context 的成本归因用）'
                AFTER selected_ids;
    END IF;
END$$
DELIMITER ;

CALL add_column_if_missing_kb_query_log();
DROP PROCEDURE add_column_if_missing_kb_query_log;
