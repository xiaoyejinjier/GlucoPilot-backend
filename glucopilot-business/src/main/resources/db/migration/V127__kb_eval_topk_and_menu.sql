-- 知识库评测：把「这一轮用了几条结果」从 JSON 里提成独立列，并补一个管理端页面菜单。
--
-- 为什么值得单独一列：评测的价值全在「两轮对比」，而 topK 是最常被调的那个旋钮
-- （P-2 就是要把默认 5 改成 3）。埋在 chunk_config 的 JSON 里，列表页没法排序/筛选，
-- 只能人肉读 run_code。列出来之后，前端可以直接把不同 topK 的两轮并排放。
--
-- 菜单 2049：/ai/kb/eval。权限点沿用 ai:kb:admin（评测会触发真实模型调用：
-- 指代改写 + 重排，和"发布/下架"同属能花钱、能改变结果的写操作），
-- 因此不授予运营角色，也不插 sys_role_menu —— 超管的权限来自 *:*:* 短路分支。

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_eval_run' AND COLUMN_NAME = 'top_k'
);
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE kb_eval_run ADD COLUMN top_k TINYINT UNSIGNED NULL COMMENT ''这一轮的结果条数（与 chunk_config.topK 同源，提列便于对比）'' AFTER chunk_config',
    'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 历史行从 JSON 回填：JSON_EXTRACT 可能返回 "5"（带引号）或 5，统一转无符号整数。
UPDATE kb_eval_run
   SET top_k = CAST(JSON_UNQUOTE(JSON_EXTRACT(chunk_config, '$.topK')) AS UNSIGNED)
 WHERE top_k IS NULL
   AND chunk_config IS NOT NULL
   AND JSON_VALID(chunk_config)
   AND JSON_EXTRACT(chunk_config, '$.topK') IS NOT NULL;

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name,
                      is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT 2049, '知识库评测', 0, 20, '/ai/kb/eval', NULL, NULL, '', 1, 0, 'C', '0', '0',
       'ai:kb:admin', 'DataAnalysis', 'migration', NOW(),
       '检索层评测：跑一轮、看历史与逐题命中（会消耗模型调用）'
 WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 2049);
