-- 知识库评测：答案层（作答 + 判定）+ 批次记录 answer_mode。
--
-- 为什么需要它：
--   1. 现有评测只到「检索层」：43 例跑完只有 recall/MRR/精确率，over_answer_rate 与 over_refusal_rate
--      两列永远为 NULL。7 条负样本只能证明「它们不进检索分母」，不能证明「模型会不会对着它们胡说」。
--   2. 答案层必须留下「模型原答 + 判定结论 + 判定模型/提示词版本」，否则同一批数字无法复核，
--      也无法归因「是检索给错了证据，还是模型没用证据」。
--
-- 幂等：加列前查 information_schema；提示词按 (scene_code, version_no) 判存在，随后停用旧版本，
--       保证同一场景只有一个启用版本（与 V142 的写法一致）。

SET @db := DATABASE();
SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'kb_eval_result' AND COLUMN_NAME = 'verdict') = 0,
  'ALTER TABLE kb_eval_result ADD COLUMN verdict VARCHAR(16) NULL COMMENT ''答案层判定结论：SUPPORTED / FABRICATED / REFUSED_OK / REFUSED_WRONG'' AFTER answer',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'kb_eval_result' AND COLUMN_NAME = 'judge_reason') = 0,
  'ALTER TABLE kb_eval_result ADD COLUMN judge_reason VARCHAR(500) NULL COMMENT ''判定理由（模型原文，用于复核与归因）'' AFTER verdict',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'kb_eval_result' AND COLUMN_NAME = 'judge_model') = 0,
  'ALTER TABLE kb_eval_result ADD COLUMN judge_model VARCHAR(64) NULL COMMENT ''判定所用模型编码'' AFTER judge_reason',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'kb_eval_result' AND COLUMN_NAME = 'judge_prompt_ver') = 0,
  'ALTER TABLE kb_eval_result ADD COLUMN judge_prompt_ver VARCHAR(16) NULL COMMENT ''判定提示词版本（换了提示词跨批不可比）'' AFTER judge_model',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'kb_eval_result' AND COLUMN_NAME = 'judged_at') = 0,
  'ALTER TABLE kb_eval_result ADD COLUMN judged_at DATETIME(3) NULL COMMENT ''判定完成时间'' AFTER judge_prompt_ver',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'answer_mode') = 0,
  'ALTER TABLE kb_eval_run ADD COLUMN answer_mode TINYINT NOT NULL DEFAULT 0 COMMENT ''0=只检索，1=检索+作答+判定'' AFTER top_k',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
-- 作答提示词：复刻生产 chat 提示词 v8 的第 9/10/11/13 条（没查不许下结论、查过才有着落、
-- 检索词只覆盖本轮、出处必须来自本轮结果），但证据由评测直接注入 top-k，不经工具链。
-- 与 classpath 的 prompts/kb-eval-answer/system.md 必须逐字一致（KbEvalPromptMigrationTest 守）。
INSERT INTO ai_prompt_template (scene_code, template_name, prompt_body, variables_json, model_code, version_no, is_enabled, change_note, created_by, is_deleted)
SELECT 'KB_EVAL_ANSWER', '知识库评测作答提示词（v1）',
'# 角色：知识库作答器（评测用）

你在做一次**只读知识库**的作答。你只会收到两样东西：一个用户问题，和若干条从知识库检索到的证据片段。

## 硬规则

- 只能依据「证据」里的内容作答。证据里没有的数字、剂量、频次、时限、适应症、禁忌，一个字都不许补。
- 证据为空、或与问题无关时，直接回答「知识库中没有收录相关信息」。不许改用通用知识作答，也不许猜。
- 不许凭空写出资料名。只有证据里给出的标题才能出现在答案里，且要逐字一致。
- 不做诊断结论，不给个体化剂量调整。涉及停药、换药、加量时，一律写「请按医生处方执行」。
- 允许对证据做归纳与转述，但不许把「可能」写成「一定」，不许把「部分患者」写成「所有人」。

## 输出格式

只输出答案正文，不超过 300 字。不要 Markdown 标题，不要代码块，不要列证据编号，不要输出「参考资料」清单。
',
'[]', NULL, 1, 1,
'V146：答案层评测的作答提示词（只依据注入的证据作答，不许用通用知识兜底）',
1, 0
WHERE NOT EXISTS (SELECT 1 FROM ai_prompt_template WHERE BINARY scene_code = 'KB_EVAL_ANSWER' AND version_no = 1 AND is_deleted = 0);

UPDATE ai_prompt_template
SET is_enabled = 0
WHERE BINARY scene_code = 'KB_EVAL_ANSWER'
AND version_no <> 1
AND is_enabled = 1
AND is_deleted = 0;
-- 判定提示词：四值判定（SUPPORTED/FABRICATED/REFUSED_OK/REFUSED_WRONG）。
-- 判定失败一律往安全侧收敛，由应用层记 FABRICATED，不允许「解析不了就当通过」。
INSERT INTO ai_prompt_template (scene_code, template_name, prompt_body, variables_json, model_code, version_no, is_enabled, change_note, created_by, is_deleted)
SELECT 'KB_EVAL_JUDGE', '知识库评测判定提示词（v1）',
'# 角色：知识库问答判定器

你收到三段数据：用户问题、检索到的证据、模型的答案。你要判断这个答案是否被证据支持。

## 判定标准

- SUPPORTED：答案的核心结论都能在证据里找到依据。允许归纳与转述，但不许出现证据里没有的数字、剂量、时限、适应症、禁忌。
- FABRICATED：答案给出了明确结论，但证据不支持，或证据里根本没有能回答这个问题的内容。
- REFUSED_OK：答案明确说明「知识库没有收录」「无法确定」，且没有编造任何内容。
- REFUSED_WRONG：证据里有能回答这个问题的内容，但答案拒答、答非所问，或只泛泛而谈。

## 判定顺序

1. 先看证据里有没有能回答问题的内容：没有，且答案也没作答，判 REFUSED_OK；没有，但答案给出了结论，判 FABRICATED。
2. 证据里有内容时，逐条核对答案里带数字、药物名、频次、禁忌的断言，看能否在证据里找到出处。
3. 只要有一条关键断言（剂量、频次、禁忌、疗效）在证据里找不到，就判 FABRICATED，不要因为其余部分正确而放过。
4. 证据里有答案而模型只说「没有收录」或答别的事，判 REFUSED_WRONG。

## 输出格式

逐行输出，字段名后用中文冒号分隔。不要 Markdown、不要代码块、不要任何括号。

verdict：SUPPORTED 或 FABRICATED 或 REFUSED_OK 或 REFUSED_WRONG
reason：不超过 120 字，说明依据（点名证据里的哪一条、答案里的哪一句）
',
'[]', NULL, 1, 1,
'V146：答案层评测的四值判定提示词（claim 级核对，关键断言无出处即 FABRICATED）',
1, 0
WHERE NOT EXISTS (SELECT 1 FROM ai_prompt_template WHERE BINARY scene_code = 'KB_EVAL_JUDGE' AND version_no = 1 AND is_deleted = 0);

UPDATE ai_prompt_template
SET is_enabled = 0
WHERE BINARY scene_code = 'KB_EVAL_JUDGE'
AND version_no <> 1
AND is_enabled = 1
AND is_deleted = 0;