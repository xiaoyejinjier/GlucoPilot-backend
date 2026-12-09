-- =====================================================================
-- V131 餐食两层营养展示：每 100g 快照 + 做法调整规则
--   1) meal_food_item 增加展示用每 100g 快照，避免详情反算舍入偏差；
--   2) 新增做法调整规则表，烹调油/含水提示可配置、可版本化；
--   3) 不改任何既有列语义，历史行两列为 NULL，由读路径反算。
-- =====================================================================

ALTER TABLE meal_food_item
  ADD COLUMN carbs_per_100g    DECIMAL(8,1) NULL COMMENT '每100g碳水快照（V131，展示用）',
  ADD COLUMN calories_per_100g DECIMAL(8,1) NULL COMMENT '每100g热量快照（V131，展示用）';

CREATE TABLE meal_cook_adjust_rule (
  id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '规则ID',
  cook_method      VARCHAR(16)     NOT NULL COMMENT '炒/煎/炸/烤/蒸/煮/炖/凉拌/生食/其他',
  oil_g            DECIMAL(5,1)    NOT NULL DEFAULT 0 COMMENT '每道菜烹调油估算克数',
  kcal_per_g       DECIMAL(4,1)    NOT NULL DEFAULT 9.0 COMMENT '每克油热量kcal',
  diluted_by_water TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否提示含水 0否1是',
  note             VARCHAR(255)    NULL COMMENT '展示提示文案',
  rule_version     VARCHAR(32)     NOT NULL DEFAULT '2026.12.1' COMMENT '规则版本',
  is_enabled       TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '是否启用 0否1是',
  created_by       BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '创建人',
  gmt_create       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  updated_by       BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '更新人',
  gmt_modified     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  deleted_by       BIGINT UNSIGNED NULL COMMENT '删除人',
  deleted_at       DATETIME(3)     NULL COMMENT '删除时间',
  is_deleted       TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
  CONSTRAINT pk_mcar_id PRIMARY KEY (id),
  UNIQUE KEY uk_mcar_method (cook_method, rule_version),
  CONSTRAINT chk_mcar_del CHECK (is_deleted IN (0, 1)),
  CONSTRAINT chk_mcar_en CHECK (is_enabled IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='餐食做法调整规则（烹调油/含水提示）';

INSERT INTO meal_cook_adjust_rule
  (cook_method, oil_g, kcal_per_g, diluted_by_water, note, rule_version, is_enabled)
VALUES
  ('炒',   8.0, 9.0, 0, NULL, '2026.12.1', 1),
  ('煎',   6.0, 9.0, 0, NULL, '2026.12.1', 1),
  ('炸',  12.0, 9.0, 0, NULL, '2026.12.1', 1),
  ('烤',   3.0, 9.0, 0, NULL, '2026.12.1', 1),
  ('蒸',   0.0, 9.0, 1, '蒸/煮类含水分，每 100g 实际浓度低于食材库数值。', '2026.12.1', 1),
  ('煮',   0.0, 9.0, 1, '蒸/煮类含水分，每 100g 实际浓度低于食材库数值。', '2026.12.1', 1),
  ('炖',   0.0, 9.0, 1, '炖煮类含汤汁，每 100g 实际浓度低于食材库数值。',   '2026.12.1', 1),
  ('凉拌', 0.0, 9.0, 0, NULL, '2026.12.1', 1),
  ('生食', 0.0, 9.0, 0, NULL, '2026.12.1', 1),
  ('其他', 0.0, 9.0, 0, NULL, '2026.12.1', 1);
