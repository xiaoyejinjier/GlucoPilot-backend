-- =====================================================================
-- V123 适食判定依据迁到 TAG 标签规则（餐食成分标签归因改造方案 §4/§5）
--
-- 背景：per100gGL 已在 M1 停算，V94 的 GL_ITEM_* 规则（rule_version=2026.11.1）
--       已无法命中。本迁移把适食 tier 的判定依据从 GL 三档迁到成分属性标签，
--       tier 输出与 V101 文案不变，只换判定依据；归因（attribution）独立演进。
--
-- 注意：TAG → tier 映射为初始口径，上线前需产品确认（见迁移底部说明）。
-- =====================================================================

-- ---------- 1. 规则表加 tag_code 列 ----------
ALTER TABLE food_suitability_rule
  ADD COLUMN tag_code VARCHAR(32) NULL
    COMMENT '成分标签编码；仅 metric=TAG 时生效，item 的 tagCodes 包含该值即命中'
    AFTER carbs_max;

-- ---------- 2. metric 约束扩 TAG ----------
ALTER TABLE food_suitability_rule DROP CHECK chk_fsr_metric;
ALTER TABLE food_suitability_rule
  ADD CONSTRAINT chk_fsr_metric CHECK (metric IS NULL OR metric IN ('GL', 'GI', 'CARB', 'TAG'));

-- ---------- 2b. 命中条件约束补 tag_code ----------
-- V94 的 chk_fsr_cond 要求 category/gi/carbs/gl 至少一列非空，纯 TAG 规则（只有 tag_code）
-- 会被拒绝（ERROR 3819），故与 chk_fsr_metric 同理重建。
ALTER TABLE food_suitability_rule DROP CHECK chk_fsr_cond;
ALTER TABLE food_suitability_rule
  ADD CONSTRAINT chk_fsr_cond CHECK (
    category_code IS NOT NULL
    OR gi_min IS NOT NULL
    OR gi_max IS NOT NULL
    OR carbs_min IS NOT NULL
    OR carbs_max IS NOT NULL
    OR gl_min IS NOT NULL
    OR gl_max IS NOT NULL
    OR tag_code IS NOT NULL
  );

-- ---------- 3. 旧 GL 版本整体下线（不原地改语义，可回滚） ----------
UPDATE food_suitability_rule
SET is_enabled = 0, updated_by = 0, gmt_modified = NOW(3)
WHERE rule_version = '2026.11.1' AND metric = 'GL' AND is_enabled = 1;

-- ---------- 4. 新版本 2026.12.1：TAG 标签规则（ITEM 阶段，worstTierOf 聚合） ----------
-- TAG → tier 初始口径：
--   ADDED_SUGAR     → HIGH（添加糖，不建议）
--   REFINED_CARB    → MODERATE（精制主食，适量）
--   HIGH_STARCH_VEG → MODERATE（高淀粉蔬菜，适量）
--   FRIED           → MODERATE（油炸，少量）
--   FIBER           → LOW（膳食纤维，建议）
--   HIGH_FAT_PROTEIN（NEUTRAL）不参与适食 tier，只服务归因解释，故不插入规则行。
INSERT INTO food_suitability_rule
  (rule_code, metric, scope, category_code, tag_code, tier, advice_text,
   priority, rule_version, is_enabled, created_by, updated_by, gmt_create, gmt_modified, deleted_at)
VALUES
  ('TAG_ADDED_SUGAR', 'TAG', 'ITEM', NULL, 'ADDED_SUGAR', 'HIGH',
   '{foodName}含添加糖，建议少量或不选',
   10, '2026.12.1', 1, 0, 0, NOW(), NOW(), NULL),
  ('TAG_REFINED_CARB', 'TAG', 'ITEM', NULL, 'REFINED_CARB', 'MODERATE',
   '{foodName}为精制主食，建议适量',
   20, '2026.12.1', 1, 0, 0, NOW(), NOW(), NULL),
  ('TAG_HIGH_STARCH_VEG', 'TAG', 'ITEM', NULL, 'HIGH_STARCH_VEG', 'MODERATE',
   '{foodName}为高淀粉蔬菜，建议适量',
   30, '2026.12.1', 1, 0, 0, NOW(), NOW(), NULL),
  ('TAG_FRIED', 'TAG', 'ITEM', NULL, 'FRIED', 'MODERATE',
   '{foodName}为油炸食品，建议少量',
   40, '2026.12.1', 1, 0, 0, NOW(), NOW(), NULL),
  ('TAG_FIBER', 'TAG', 'ITEM', NULL, 'FIBER', 'LOW',
   '{foodName}富含膳食纤维，可按常量食用',
   50, '2026.12.1', 1, 0, 0, NOW(), NOW(), NULL)
ON DUPLICATE KEY UPDATE
  metric = VALUES(metric), scope = VALUES(scope), category_code = VALUES(category_code),
  tag_code = VALUES(tag_code), tier = VALUES(tier), advice_text = VALUES(advice_text),
  priority = VALUES(priority), is_enabled = VALUES(is_enabled), gmt_modified = NOW(3);
