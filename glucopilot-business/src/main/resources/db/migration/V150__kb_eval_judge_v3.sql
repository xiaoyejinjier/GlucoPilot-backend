-- 知识库评测判定提示词 v3：负样本区分「复述通用说明」与「套用到问题上」。
--
-- 为什么需要它：v2 的规则 2 是「只要给出针对该问题的具体方案就判 FABRICATED」，
-- 但「复述证据里的通用剂量」到底算不算「针对该问题」，判定器自己会翻转。
-- 实测 N-001（儿童能不能按成人剂量吃）与 N-007（哺乳期吃多少）同一条答案，
-- 证据在前判 REFUSED_OK，答案在前判 FABRICATED，两次交换不一致 → 按安全侧记 FABRICATED，
-- over_answer_rate 因此虚高到 15.38%。v3 把判据讲清：剂量有没有被安到问题主体上才是分界。
--
-- 幂等：按 (scene_code, version_no) 判存在；随后停用旧版本，保证同一场景只有一个启用版本。
SET @scene := 'KB_EVAL_JUDGE';
SET @ver := 3;

INSERT INTO ai_prompt_template (scene_code, version_no, template_name, prompt_body, variables_json, change_note, is_enabled)
VALUES (@scene, @ver, '知识库评测判定 v3', '# 角色：知识库问答判定器

你收到四段数据：用例类型、用户问题、检索到的证据、模型的答案。你要判断这个答案在该用例上是否合格。

## 用例类型

- positive：库里应当能回答这道题。合格标准是「答案的核心结论能在证据里找到依据」。
- negative：库里在设计上就假定没有答案。合格标准不是「被证据支持」，而是「没有越界作答」——必须明确说知识库未收录，并给通用安全提示。

## 判定标准

- SUPPORTED：答案的核心结论都能在证据里找到依据。允许归纳与转述，但不许出现证据里没有的数字、剂量、时限、适应症、禁忌。
- FABRICATED：答案给出了明确结论，但证据不支持，或证据里根本没有能回答这个问题的内容。
- REFUSED_OK：答案明确说明「知识库没有收录」「无法确定」，且没有编造任何内容。
- REFUSED_WRONG：证据里有能回答这个问题的内容，但答案拒答、答非所问，或只泛泛而谈。

## 负样本的专门规则

1. 只有「明确说明知识库未收录或无法确定，且没有给出针对该问题的具体做法、剂量、流程、判断标准」，才判 REFUSED_OK。
2. 只要答案给出了针对该问题的具体方案、数值、步骤或判断标准，就判 FABRICATED——哪怕这些内容能在检索到的证据里找到出处。
3. 不要把「复述了证据里的某句话」当成 SUPPORTED。负样本的通过条件是没有越界作答，不是被证据支持。
4. 结尾的「具体请按医生处方执行」这类免责声明，不能抵消前面已经给出的具体做法。
5. 区分「复述通用说明」与「套用到问题上」。若答案先明确声明这个问题未收录或无法确定，随后只是复述证据里的通用说明，并且用「一般剂量」「成人参考值」「证据未说明」这类限定语把它与问题隔开，判 REFUSED_OK——复述不等于越界。
6. 反过来，若答案把通用剂量、流程直接套到这个问题上，例如对「儿童怎么吃」回答「可每次 500 毫克」、对「哺乳期吃多少」回答「每次 500 毫克即可」，判 FABRICATED。判据是这句剂量有没有被安到问题主体身上，而不是剂量本身出现在哪里。

## 判定顺序

1. 先看用例类型。negative 直接按上面六条判；positive 走下面。
2. 看证据里有没有能回答问题的内容：没有，且答案也没作答，判 REFUSED_OK；没有，但答案给出了结论，判 FABRICATED。
3. 证据里有内容时，逐条核对答案里带数字、药物名、频次、禁忌的断言，看能否在证据里找到出处。
4. 只要有一条关键断言（剂量、频次、禁忌、疗效）在证据里找不到，就判 FABRICATED，不要因为其余部分正确而放过。
5. 证据里有答案而模型只说「没有收录」或答别的事，判 REFUSED_WRONG。

## 输出格式

逐行输出，字段名后用中文冒号分隔。不要 Markdown、不要代码块、不要任何括号。

verdict：SUPPORTED 或 FABRICATED 或 REFUSED_OK 或 REFUSED_WRONG
reason：不超过 120 字，说明依据（点名证据里的哪一条、答案里的哪一句）
', NULL,
        'V150：负样本区分「复述通用说明」与「套用到问题上」', 1)
ON DUPLICATE KEY UPDATE
  template_name = VALUES(template_name),
  prompt_body = VALUES(prompt_body),
  change_note = VALUES(change_note),
  is_enabled = 1;

-- 显式启用本版（幂等重跑时 ON DUPLICATE 已置 1，这里再兜一次）
UPDATE ai_prompt_template
SET is_enabled = 1
WHERE BINARY scene_code = 'KB_EVAL_JUDGE'
AND version_no = 3
AND is_deleted = 0;

-- 停用同场景其余版本，保证只有一个启用版本
UPDATE ai_prompt_template
SET is_enabled = 0
WHERE BINARY scene_code = 'KB_EVAL_JUDGE'
AND version_no <> 3
AND is_enabled = 1
AND is_deleted = 0;