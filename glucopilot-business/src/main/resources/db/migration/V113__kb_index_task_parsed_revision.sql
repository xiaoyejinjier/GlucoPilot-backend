-- V113：kb_index_task 增加 parsed_revision（开工前的第三道版本比对）。
--
-- 为什么需要它：管道在步③落块之前要比对三件事（见 AI-知识库离线索引管道实现.md §4.3）——
--   kb_index_task.doc_version       == kb_doc_version.doc_version       （同一把钥匙，天然成立）
--   kb_doc_version.review_state     == 'PUBLISHED'                      （且仍在有效期）
--   kb_doc_version.parsed_revision  == 任务创建时记下的那个值
-- 前两条靠现有列就能比；第三条必须把「任务创建那一刻的解析修订号」存下来，否则运行期运营
-- 又改了一遍块级编辑（parsed_revision+1）也无从发现——那会把旧稿写成线上索引，
-- 表现为「检索结果与后台看到的正文不一致」，是本系统里最难排查的一类错误。
--
-- 允许 NULL：本轮还没有发布接口（任务行由管理端那批创建）。NULL 表示「没记录，跳过这一条比对」，
-- 语义是保守的（宁可多索引一次，也不假装比过）。发布接口落地时必须写入它。
--
-- 幂等写法（information_schema + 存储过程）：与 V112 一致，便于各环境重复执行。

DROP PROCEDURE IF EXISTS add_column_if_missing_kb_index_task;

DELIMITER $$
CREATE PROCEDURE add_column_if_missing_kb_index_task()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_index_task' AND COLUMN_NAME = 'parsed_revision'
    ) THEN
        ALTER TABLE kb_index_task
            ADD COLUMN parsed_revision INT UNSIGNED NULL
                COMMENT '任务创建时的 kb_doc_version.parsed_revision（NULL=不参与比对）' AFTER doc_version;
    END IF;
END$$
DELIMITER ;

CALL add_column_if_missing_kb_index_task();

DROP PROCEDURE IF EXISTS add_column_if_missing_kb_index_task;
