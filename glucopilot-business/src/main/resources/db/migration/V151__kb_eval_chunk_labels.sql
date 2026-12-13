-- V151：评测从「文档级」下探到「块级」
--
-- 为什么需要它：文档级 Recall 已经 100%，但 Q-U-09（忘吃二甲双胍怎么补）答不出来——
-- 文档进 top5 了，真正回答问题的那个块没进。文档级指标到此封顶，看不出"切块/排序"这一层的问题。
--
-- 三件事：
--   1) 新表 kb_eval_case_chunk：记录"这道题应该由哪几个块回答"，grade 2=必需 / 1=可替代；
--   2) kb_eval_result 记录逐题的块级命中、块级精确率、nDCG；
--   3) kb_eval_run 记录汇总值，并在 kb_eval_case 上加标注版本（标注也是题库的一部分，
--      改了标注必须 bump 版本，否则两轮不可比）。
--
-- 幂等：建表用 IF NOT EXISTS；加列先查 information_schema 再 PREPARE（MySQL 8 没有 ADD COLUMN IF NOT EXISTS）。

CREATE TABLE IF NOT EXISTS kb_eval_case_chunk (
  id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  case_id       BIGINT UNSIGNED NOT NULL                COMMENT 'kb_eval_case.id',
  chunk_id      BIGINT UNSIGNED NOT NULL                COMMENT 'kb_chunk.id（重新切块后会变，过期标注由 label-progress 的 stale 计数暴露）',
  doc_id        BIGINT UNSIGNED NOT NULL                COMMENT '冗余的 kb_doc.id，便于按文档聚合',
  doc_version   INT             NULL                    COMMENT '标注时的文档版本',
  chunk_index   INT             NULL                    COMMENT '块在文档内的序号，便于人工核对',
  grade         TINYINT         NOT NULL DEFAULT 1      COMMENT '2=必需（缺这个块就答不出）/ 1=可替代（能支撑结论即可）',
  note          VARCHAR(200)    NULL                    COMMENT '标注备注，例如"这一块才是漏服的具体处理"',
  labeled_by    BIGINT          NULL                    COMMENT '标注人（RuoYi user_id）',
  labeled_at    DATETIME(3)     NULL                    COMMENT '标注时间',
  gmt_create    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_kecch_case_chunk (case_id, chunk_id),
  KEY idx_kecch_chunk (chunk_id),
  KEY idx_kecch_case (case_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='评测用例的块级标注（一道题可以有多个正确块）';

-- kb_eval_result：逐题块级结果
SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_result' AND COLUMN_NAME = 'chunk_hit');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_result ADD COLUMN chunk_hit TINYINT NULL COMMENT ''前 topK 里是否命中 grade>=1 的块（仅对已标注的题）'' AFTER score', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_result' AND COLUMN_NAME = 'chunk_precision');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_result ADD COLUMN chunk_precision DECIMAL(4,3) NULL COMMENT ''topK 里 grade>=1 的比例'' AFTER chunk_hit', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_result' AND COLUMN_NAME = 'ndcg5');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_result ADD COLUMN ndcg5 DECIMAL(5,4) NULL COMMENT ''块级 nDCG@topK：gain=2^grade-1，折扣 log2(i+2)'' AFTER chunk_precision', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_result' AND COLUMN_NAME = 'chunk_labels');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_result ADD COLUMN chunk_labels INT NULL COMMENT ''该题标了几个块：0/空=没标过，不能当"标了但没命中"'' AFTER ndcg5', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- kb_eval_run：块级汇总
SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'chunk_recall5');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_run ADD COLUMN chunk_recall5 DECIMAL(5,4) NULL COMMENT ''块级召回：命中任一 grade>=1 块的题数 / 有标注的可答题数'' AFTER cas_proxy', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'ndcg5');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_run ADD COLUMN ndcg5 DECIMAL(5,4) NULL COMMENT ''块级 nDCG@topK 的平均值（分母=有标注的可答题）'' AFTER chunk_recall5', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'chunk_precision');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_run ADD COLUMN chunk_precision DECIMAL(4,3) NULL COMMENT ''块级精确率：topK 里 grade>=1 的平均比例'' AFTER ndcg5', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'labeled_cases');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_run ADD COLUMN labeled_cases INT NULL COMMENT ''本轮有块级标注的可答题数（块级三指标的分母）'' AFTER chunk_precision', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'chunk_label_version');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_run ADD COLUMN chunk_label_version INT NULL COMMENT ''本轮用到的标注集版本（取已标注用例的最大版本）'' AFTER labeled_cases', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- kb_eval_case：标注版本（进题库指纹：改标注 = 改题库）
SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_case' AND COLUMN_NAME = 'chunk_label_version');
SET @ddl := IF(@col = 0, 'ALTER TABLE kb_eval_case ADD COLUMN chunk_label_version INT NOT NULL DEFAULT 0 COMMENT ''块级标注版本：每次改标注 +1，随题库指纹一起变'' AFTER case_set_version', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
