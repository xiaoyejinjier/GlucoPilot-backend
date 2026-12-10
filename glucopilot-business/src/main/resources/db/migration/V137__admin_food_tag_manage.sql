-- =====================================================================
-- V137 管理端食物属性标签（admin端食物属性标签管理改造方案 §4/§8）
--
-- 1) food_tag_rel 唯一键 (food_id, tag_code) 不含 is_deleted：历史软删行会占住
--    唯一键，导致“取消后重新添加同一标签”撞键。关联表本身改为物理删除
--    （Service 层一律走手写 DELETE，不再用 MyBatis-Plus 内置 delete），
--    这里先清掉历史软删行释放唯一键。
-- 2) 新编码格式约束：TAG_ + tagCode 要落 food_suitability_rule.rule_code(32)，
--    故 tagCode 上限 28 位（4 + 28 = 32）。
-- =====================================================================

-- ---------- 1. 清理历史软删关联，释放唯一键 ----------
DELETE FROM food_tag_rel WHERE is_deleted = 1;

-- ---------- 2. 标签编码格式约束（MySQL 8.0.16+ 支持 CHECK + REGEXP） ----------
ALTER TABLE food_tag
  ADD CONSTRAINT chk_ft_code_fmt
  CHECK (tag_code REGEXP '^[A-Z][A-Z0-9_]{2,28}$');
