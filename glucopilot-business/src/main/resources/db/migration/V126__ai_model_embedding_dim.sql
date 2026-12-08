-- 2026-12-07：向量维度归属模型
--
-- 为什么加这一列
--   维度是模型属性，不是知识库属性。原来只有 ai.kb.embed.dim 一处配置，
--   换个模型（1024 → 1536）就得改 yaml 重启，而且改漏了要等第一次索引才炸。
--   现在：ai_model_config.embedding_dim 优先，ai.kb.embed.dim 只做兜底（并且代表
--   PG 里 vector(N) 的列宽，二者不一致时启动期直接报错而不是静默截断）。
--
-- 为什么允许 NULL
--   只有 capability 含 embed 的行才有意义；对话/视觉行留空，
--   也兼容「先录模型、维度以后再定」的录入顺序。
ALTER TABLE ai_model_config
    ADD COLUMN embedding_dim INT UNSIGNED NULL
        COMMENT '向量维度（仅 capability 含 embed 时有效；NULL = 沿用 ai.kb.embed.dim）'
        AFTER capability;