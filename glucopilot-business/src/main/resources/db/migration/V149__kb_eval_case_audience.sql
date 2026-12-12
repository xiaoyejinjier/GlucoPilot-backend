-- V149：评测用例补「受众」+ 首批扩充用例
--
-- 背景：语料按受众分成「用户侧（USER）」「医生侧（DOCTOR）」「两侧（BOTH）」，
-- 检索时受众是硬过滤（用户侧只看 USER/BOTH，医生侧只看 DOCTOR/BOTH）。
-- 评测原来一律按 USER 检索，导致医生侧文档（剂量、筛查阈值这类）永远召不回来，
-- 用这些文档出的题必然 0 分——不是检索坏了，是评测把受众写死了。

-- 1) 加列（幂等：MySQL 8 没有 ADD COLUMN IF NOT EXISTS，查 information_schema 再 PREPARE）
SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_case' AND COLUMN_NAME = 'audience');
SET @ddl := IF(@col = 0,
  'ALTER TABLE kb_eval_case ADD COLUMN audience VARCHAR(8) NOT NULL DEFAULT ''USER''
     COMMENT ''该题按哪个受众检索：USER 用户侧 / DOCTOR 医生侧'' AFTER category',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
