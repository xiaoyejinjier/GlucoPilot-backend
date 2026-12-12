-- 知识库评测：用例集版本化（B 阶段）。
--
-- 为什么需要它：
--   同一批数字必须能回答「是拿哪一版用例集跑出来的」。现在 kb_eval_case 是可随手改的表，
--   改了题或标签之后直接再跑一轮，两轮数字会被并排放进批次列表里——读者不知道分母变了，
--   会把「换题带来的提升」当成「检索变好了」。这就是评测里最常见的一种自欺。
--
-- 做法：
--   1. kb_eval_case 每行记录它属于哪一版（case_set_version）与自身的指纹（content_hash）；
--   2. kb_eval_case_set 记录每个登记过的版本的「整集指纹」与用例数，是版本的权威清单；
--   3. kb_eval_run 记录本批次用的是哪一版，便于按版本分组比较；
--   4. 应用层跑批前比对「当前启用用例集的指纹」与「最新登记版本」——不一致就拒绝跑，
--      要求先登记新版本（改题必须 bump，这一条由代码强制，不靠自觉）。
--
-- 幂等：加列前查 information_schema；建表用 IF NOT EXISTS。

SET @db := DATABASE();

SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'kb_eval_case' AND COLUMN_NAME = 'case_set_version') = 0,
  'ALTER TABLE kb_eval_case ADD COLUMN case_set_version INT NOT NULL DEFAULT 1 COMMENT ''所属用例集版本（改题或改标签必须 bump）'' AFTER category',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'kb_eval_case' AND COLUMN_NAME = 'content_hash') = 0,
  'ALTER TABLE kb_eval_case ADD COLUMN content_hash CHAR(64) NULL COMMENT ''单条用例指纹：题面 + 标签 + 难度，用于发现「改了却没 bump」'' AFTER case_set_version',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'case_set_version') = 0,
  'ALTER TABLE kb_eval_run ADD COLUMN case_set_version INT NULL COMMENT ''本批次使用的用例集版本'' AFTER case_count',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS kb_eval_case_set (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  version INT NOT NULL COMMENT '用例集版本号，从 1 开始连续递增',
  content_hash CHAR(64) NOT NULL COMMENT '整集指纹：启用用例逐条指纹排序后再哈希',
  case_count INT NOT NULL COMMENT '登记时的启用用例数',
  note VARCHAR(200) NULL COMMENT '本次登记的变更说明（为什么 bump）',
  created_by BIGINT NULL COMMENT '登记人',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '登记时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_kecs_version (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库评测用例集版本清单';
