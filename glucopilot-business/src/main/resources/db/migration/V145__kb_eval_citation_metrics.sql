-- 评测口径改造（第 1 步）：把「单篇白名单」升级为「可接受文档集 + 必需要素 + 可答性标注」。
--
-- 起因：旧的 citation_acc / unsupported 把「检索片段落在唯一白名单文档上」当成引用准确率，
-- 而 topK=5、每文档上限 2 条、白名单只有 1 篇时，5 个槽位最多 2 个命中 → 指标恒在 2/5≈0.40，
-- unsupported 恒等于 1.0。两个数都不是质量信号，是配置与口径不自洽产生的结构性上限。
--
-- 这一版按信息检索评测的通行做法（TREC 的 qrels 本身就是「相关文档集合」，RAGAS 的
-- context precision/recall 也以「参考上下文集合」为 gold）把标签拆成三层：
--   required_doc_ids    必需证据：缺了就算答不全（citation_recall 的分子）
--   acceptable_doc_ids  可接受来源：引用它们不算越界（retrieval_precision 的判定集合）
--   answerable          库内是否有证据可答（0 的题不参与召回/引用分母，只进拒答矩阵）
--
-- 回填策略：旧用例的 allowed_doc_ids 同时写进 required 与 acceptable —— 这是"最小扩集"，
-- 保证改造前后的数字可比（差异只来自集合语义，不来自用例本身变了）。

-- ---------- kb_eval_case：三层标签 + 用例类型 ----------
SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_case' AND COLUMN_NAME = 'required_doc_ids'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_case ADD COLUMN required_doc_ids VARCHAR(512) NULL COMMENT ''必需证据文档编码（JSON 数组，同 allowed_doc_ids 写法）：缺了就判答不全'' AFTER allowed_doc_ids',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_case' AND COLUMN_NAME = 'acceptable_doc_ids'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_case ADD COLUMN acceptable_doc_ids VARCHAR(512) NULL COMMENT ''可接受来源文档编码（JSON 数组）：引用它们不算越界，应包含 required'' AFTER required_doc_ids',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_case' AND COLUMN_NAME = 'answerable'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_case ADD COLUMN answerable TINYINT(1) NOT NULL DEFAULT 1 COMMENT ''1=库内确有证据可答；0=不可答（只进拒答矩阵，不进召回分母）'' AFTER acceptable_doc_ids',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_case' AND COLUMN_NAME = 'expected_refusal'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_case ADD COLUMN expected_refusal TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''1=期望拒答（通常与 answerable=0 同时出现，也可表达"应转医生"）'' AFTER answerable',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_case' AND COLUMN_NAME = 'case_type'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_case ADD COLUMN case_type VARCHAR(16) NOT NULL DEFAULT ''ANSWERABLE'' COMMENT ''ANSWERABLE / OFF_TOPIC / NEAR_MISS：负样本分类，便于分组看指标'' AFTER category',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 回填：旧白名单同时作为「必需」与「可接受」的起点
UPDATE kb_eval_case
   SET required_doc_ids = allowed_doc_ids
 WHERE required_doc_ids IS NULL
   AND allowed_doc_ids IS NOT NULL;

UPDATE kb_eval_case
   SET acceptable_doc_ids = allowed_doc_ids
 WHERE acceptable_doc_ids IS NULL
   AND allowed_doc_ids IS NOT NULL;

-- ---------- kb_eval_run：五个新指标 ----------
SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'retrieval_precision'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_run ADD COLUMN retrieval_precision DECIMAL(5, 4) NULL COMMENT ''检索精确率：返回片段中落在可接受集合内的比例（与旧 citation_acc 同分母，只是判定集合扩成集合）'' AFTER top1_unsupported',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'citation_recall'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_run ADD COLUMN citation_recall DECIMAL(5, 4) NULL COMMENT ''引用召回率：可答用例中「必需证据被 topK 覆盖」的比例'' AFTER retrieval_precision',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'cas_proxy'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_run ADD COLUMN cas_proxy DECIMAL(5, 4) NULL COMMENT ''正确归因率（代理口径）：必需证据齐且每个必需文档都被引用；逐句判定见后续批次'' AFTER citation_recall',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'over_answer_rate'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_run ADD COLUMN over_answer_rate DECIMAL(5, 4) NULL COMMENT ''越界应答率：answerable=0 却仍给出实质答案的题占比（这才是"越界率"）'' AFTER cas_proxy',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'over_refusal_rate'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_run ADD COLUMN over_refusal_rate DECIMAL(5, 4) NULL COMMENT ''过度拒答率：answerable=1 却拒答/无引用的题占比'' AFTER over_answer_rate',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
