-- =====================================================================
-- V122 成分属性标签体系（餐食成分标签归因改造方案 §3）
-- 设计要点：
--   1) 标签由服务端唯一派生，模型/客户端永不直出标签（防伪造）。
--   2) 标签挂载在现有 food_nutrition 上（food_tag_rel），不新建平行成分库。
--   3) 标签快照落 meal_food_item.tag_codes，保存后标签库调整不影响历史归因。
--   4) ingredient_key 用于跨餐次聚合：F:{foodId} 或 N:{归一化名}#{分类}；
--      草稿行（shelf_status=0）不进 ingredient_key。
--   5) 本迁移为版本化迁移，Flyway 保证只执行一次；DML 用 INSERT..SELECT 按 food_name
--      匹配现存食物，避免依赖自增 id，天然只打标实际存在的行。
-- =====================================================================

-- ---------- ① 标签字典 ----------
CREATE TABLE food_tag (
  id          BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT COMMENT '标签ID',
  tag_code    VARCHAR(32)      NOT NULL COMMENT 'HIGH_STARCH_VEG/ADDED_SUGAR/REFINED_CARB/FRIED/HIGH_FAT_PROTEIN/FIBER',
  tag_name    VARCHAR(32)      NOT NULL COMMENT '展示名',
  tag_group   VARCHAR(16)      NOT NULL COMMENT 'CARB_QUALITY/SUGAR/FAT_PROTEIN/FIBER',
  direction   VARCHAR(8)       NOT NULL COMMENT 'RISK/NEUTRAL/POSITIVE',
  priority    INT UNSIGNED     NOT NULL DEFAULT 100 COMMENT '归因排序，升序优先',
  copy_tpl    VARCHAR(255)     NULL     COMMENT '归因文案模板，支持 {foodNames}',
  is_enabled  TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '是否启用 0否1是',
  created_by  BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '创建人',
  gmt_create  DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  updated_by  BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '更新人',
  gmt_modified DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  deleted_by  BIGINT UNSIGNED  NULL     COMMENT '删除人',
  deleted_at  DATETIME(3)      NULL     COMMENT '删除时间',
  is_deleted  TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
  CONSTRAINT pk_id PRIMARY KEY (id),
  UNIQUE KEY uk_ft_code (tag_code),
  CONSTRAINT chk_ft_dir CHECK (direction IN ('RISK', 'NEUTRAL', 'POSITIVE')),
  CONSTRAINT chk_ft_en CHECK (is_enabled IN (0, 1)),
  CONSTRAINT chk_ft_del CHECK (is_deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='成分属性标签字典';

INSERT INTO food_tag
  (tag_code, tag_name, tag_group, direction, priority, copy_tpl, is_enabled,
   created_by, updated_by, gmt_create, gmt_modified, deleted_at)
VALUES
  ('ADDED_SUGAR',     '添加糖 / 隐形糖', 'SUGAR',       'RISK',    10,
   '检测到添加糖 / 隐形糖（{foodNames}），这类成分常见于餐后上升较快的餐次。', 1, 0, 0, NOW(3), NOW(3), NULL),
  ('REFINED_CARB',    '精制主食',        'CARB_QUALITY','RISK',    20,
   '检测到精制主食（{foodNames}），是餐后血糖上升的常见碳水来源。', 1, 0, 0, NOW(3), NOW(3), NULL),
  ('HIGH_STARCH_VEG', '高淀粉蔬菜',      'CARB_QUALITY','RISK',    30,
   '检测到高淀粉蔬菜（{foodNames}），这类成分是容易被忽略的主食级碳水。', 1, 0, 0, NOW(3), NOW(3), NULL),
  ('FRIED',           '油炸 / 高油',     'FAT_PROTEIN', 'RISK',    40,
   '检测到油炸 / 高油成分（{foodNames}），可能使餐后血糖延迟升高并持续较久。', 1, 0, 0, NOW(3), NOW(3), NULL),
  ('HIGH_FAT_PROTEIN','高蛋白 / 高脂肪', 'FAT_PROTEIN', 'NEUTRAL', 50,
   '该餐含高蛋白 / 高脂肪成分（{foodNames}），可能解释餐后血糖延迟升高或持续偏高。', 1, 0, 0, NOW(3), NOW(3), NULL),
  ('FIBER',           '膳食纤维',        'FIBER',       'POSITIVE',60,
   '该餐含膳食纤维（{foodNames}），有助于延缓餐后血糖上升。', 1, 0, 0, NOW(3), NOW(3), NULL);

-- ---------- ② 成分↔标签（挂在现有营养库上） ----------
CREATE TABLE food_tag_rel (
  id               BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT COMMENT '关联ID',
  food_id          BIGINT UNSIGNED  NOT NULL COMMENT 'food_nutrition.id',
  tag_code         VARCHAR(32)      NOT NULL COMMENT 'food_tag.tag_code',
  source           VARCHAR(8)       NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL/RULE',
  confidence_level TINYINT UNSIGNED NULL     COMMENT '标签置信 0-100，兜底规则派生时偏低',
  created_by  BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '创建人',
  gmt_create  DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  updated_by  BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '更新人',
  gmt_modified DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  deleted_by  BIGINT UNSIGNED  NULL     COMMENT '删除人',
  deleted_at  DATETIME(3)      NULL     COMMENT '删除时间',
  is_deleted  TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
  CONSTRAINT pk_id PRIMARY KEY (id),
  UNIQUE KEY uk_ftr_food_tag (food_id, tag_code),
  KEY idx_ftr_tag (tag_code),
  CONSTRAINT chk_ftr_src CHECK (source IN ('MANUAL', 'RULE')),
  CONSTRAINT chk_ftr_del CHECK (is_deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='成分属性标签关联（快照来源）';

-- ---------- ③ 别名（匹配用，不做展示） ----------
CREATE TABLE food_alias (
  id         BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT COMMENT '别名ID',
  food_id    BIGINT UNSIGNED  NOT NULL COMMENT 'food_nutrition.id',
  alias      VARCHAR(64)      NOT NULL COMMENT '原始别名',
  alias_norm VARCHAR(64)      NOT NULL COMMENT '归一化别名（复用 MealFoodCatalogService.normalizeName）',
  created_by  BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '创建人',
  gmt_create  DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  updated_by  BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '更新人',
  gmt_modified DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  deleted_by  BIGINT UNSIGNED  NULL     COMMENT '删除人',
  deleted_at  DATETIME(3)      NULL     COMMENT '删除时间',
  is_deleted  TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
  CONSTRAINT pk_id PRIMARY KEY (id),
  UNIQUE KEY uk_fa_norm (alias_norm),
  KEY idx_fa_food (food_id),
  CONSTRAINT chk_fa_del CHECK (is_deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='成分别名表（番茄→西红柿、马铃薯→土豆）';

-- ---------- ④ 明细快照两列（跨餐聚合键 + 标签快照） ----------
ALTER TABLE meal_food_item
  ADD COLUMN ingredient_key VARCHAR(64) NULL
    COMMENT '成分归一化键：F:{foodId} 或 N:{归一化名}#{分类}'
    AFTER cook_method,
  ADD COLUMN tag_codes VARCHAR(255) NULL
    COMMENT '保存时点的标签快照，逗号分隔'
    AFTER ingredient_key,
  ADD KEY idx_mfi_ingredient (ingredient_key);

-- ---------- ⑤ 别名种子（按现存 food_name 匹配挂 food_id） ----------
-- 注意：food_nutrition 唯一键是 uk_cat_name(category_code, food_name, is_deleted)，food_name 本身不唯一；
-- 而同名食物跨分类存在时 JOIN 会产生多行同 alias_norm，撞 uk_fa_norm。故按 alias_norm 聚合取 MIN(food_id)，
-- 保证同一别名只指向一条库记录（别名本来就只保留一个权威指向）。
INSERT INTO food_alias (food_id, alias, alias_norm, created_by, updated_by, gmt_create, gmt_modified, deleted_at)
SELECT MIN(f.id), a.alias, a.alias_norm, 0, 0, NOW(3), NOW(3), NULL
FROM food_nutrition f
JOIN (
  SELECT '西红柿' AS food_name, '番茄' AS alias, '番茄' AS alias_norm
  UNION ALL SELECT '西红柿', '西红柿', '西红柿'
  UNION ALL SELECT '米饭', '白米饭', '白米饭'
  UNION ALL SELECT '米饭', '大米饭', '大米饭'
  UNION ALL SELECT '馒头', '白馒头', '白馒头'
  UNION ALL SELECT '面条', '白面条', '白面条'
) a ON a.food_name = f.food_name
WHERE f.is_deleted = 0
GROUP BY a.alias_norm, a.alias;

-- ---------- ⑥ 现网食物打标（按 food_name 匹配，source=MANUAL） ----------
-- 精制主食：米饭 / 面条 / 馒头（大类 1），苏打饼干（大类 9，精制碳水）
INSERT INTO food_tag_rel (food_id, tag_code, source, confidence_level, created_by, updated_by, gmt_create, gmt_modified, deleted_at)
SELECT f.id, 'REFINED_CARB', 'MANUAL', 95, 0, 0, NOW(3), NOW(3), NULL
FROM food_nutrition f
WHERE f.is_deleted = 0
  AND ((f.category_code = 1 AND f.food_name IN ('米饭', '面条', '馒头'))
       OR (f.category_code = 9 AND f.food_name = '苏打饼干'));

-- 膳食纤维：绿叶蔬菜 / 豆类（西兰花、黄瓜、西红柿、豆腐）
INSERT INTO food_tag_rel (food_id, tag_code, source, confidence_level, created_by, updated_by, gmt_create, gmt_modified, deleted_at)
SELECT f.id, 'FIBER', 'MANUAL', 90, 0, 0, NOW(3), NOW(3), NULL
FROM food_nutrition f
WHERE f.is_deleted = 0
  AND f.food_name IN ('西兰花', '黄瓜', '西红柿', '豆腐');
