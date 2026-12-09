-- =====================================================================
-- V130 晚餐常见成分：草稿行审核通过 + 锁定熟重口径（第二阶段前置 D7c）
--
-- 编号说明：V124–V129 已被健康数据/知识库/成分标签模块占用，本迁移顺延到 V130。
--
-- 背景：实测 2026-12-07 晚餐（米粉/牛肉/酸菜/香菜/葱/辣椒碎）在识别时已由
--       MealFoodCatalogService#insertRecognitionDraft 自动落库，但都是
--       shelf_status=0 + nutrition_source='AI_ESTIMATE' 的草稿行，对用户不可见，
--       导致 meal_food_item.library_status 一直无法变成 AVAILABLE。
--
-- 与后台审核保持一致：AdminFoodService#save 的审核动作是
--       enabled=true 且 nutrition_source='AI_ESTIMATE' → 置 shelf_status=1、nutrition_source='AI_REVIEWED'。
--       本迁移复用同一语义，不写成 MANUAL（MANUAL 表示人工录入，不是审核过的 AI 估算）。
--
-- 口径（方案 A，2026-12-07 拍板）：food_nutrition 一律存「熟重/可食部」营养值，
--       与 meal_food_item.weight_g（端上桌重量）同一状态；干制品单独建行并在名称标注。
--       营养值为常见中国食物成分表量级，属初始口径，上线前需营养师复核。
-- =====================================================================

-- 米粉：草稿给的 80g 碳水/100g 是干米粉值；本行锁定为「煮熟/湿米粉」口径
UPDATE food_nutrition
SET carbs_per_100g = 25.6, calories_per_100g = 110.0, gi_value = 55.0,
    shelf_status = 1, nutrition_source = 'AI_REVIEWED',
    updated_by = 0, gmt_modified = NOW(3)
WHERE food_name = '米粉' AND is_deleted = 0
  AND nutrition_source = 'AI_ESTIMATE' AND shelf_status = 0;

-- 牛肉：草稿 250kcal/0 碳水偏高，按瘦牛肉校正；无可靠 GI，置空
UPDATE food_nutrition
SET carbs_per_100g = 1.2, calories_per_100g = 125.0, gi_value = NULL,
    shelf_status = 1, nutrition_source = 'AI_REVIEWED',
    updated_by = 0, gmt_modified = NOW(3)
WHERE food_name = '牛肉' AND is_deleted = 0
  AND nutrition_source = 'AI_ESTIMATE' AND shelf_status = 0;

-- 酸菜
UPDATE food_nutrition
SET carbs_per_100g = 3.4, calories_per_100g = 15.0, gi_value = NULL,
    shelf_status = 1, nutrition_source = 'AI_REVIEWED',
    updated_by = 0, gmt_modified = NOW(3)
WHERE food_name = '酸菜' AND is_deleted = 0
  AND nutrition_source = 'AI_ESTIMATE' AND shelf_status = 0;

-- 香菜
UPDATE food_nutrition
SET carbs_per_100g = 3.6, calories_per_100g = 23.0, gi_value = NULL,
    shelf_status = 1, nutrition_source = 'AI_REVIEWED',
    updated_by = 0, gmt_modified = NOW(3)
WHERE food_name = '香菜' AND is_deleted = 0
  AND nutrition_source = 'AI_ESTIMATE' AND shelf_status = 0;

-- 葱
UPDATE food_nutrition
SET carbs_per_100g = 4.9, calories_per_100g = 30.0, gi_value = NULL,
    shelf_status = 1, nutrition_source = 'AI_REVIEWED',
    updated_by = 0, gmt_modified = NOW(3)
WHERE food_name = '葱' AND is_deleted = 0
  AND nutrition_source = 'AI_ESTIMATE' AND shelf_status = 0;

-- 干辣椒碎：草稿 15g 碳水偏低，按干辣椒校正（调味用量，实际摄入极少）
UPDATE food_nutrition
SET carbs_per_100g = 52.0, calories_per_100g = 290.0, gi_value = NULL,
    shelf_status = 1, nutrition_source = 'AI_REVIEWED',
    updated_by = 0, gmt_modified = NOW(3)
WHERE food_name = '干辣椒碎' AND is_deleted = 0
  AND nutrition_source = 'AI_ESTIMATE' AND shelf_status = 0;

-- 辣椒碎：鲜辣椒口径（与干辣椒碎分开维护，避免同一名称两套值）
UPDATE food_nutrition
SET carbs_per_100g = 9.0, calories_per_100g = 40.0, gi_value = NULL,
    shelf_status = 1, nutrition_source = 'AI_REVIEWED',
    updated_by = 0, gmt_modified = NOW(3)
WHERE food_name = '辣椒碎' AND is_deleted = 0
  AND nutrition_source = 'AI_ESTIMATE' AND shelf_status = 0;

-- 干米粉单独建行：方案 A 要求干湿不混算，干制品按名称区分而非同一行两套值。
-- 幂等：同名在架行已存在时不动。
INSERT INTO food_nutrition
  (food_name, category_code, carbs_per_100g, calories_per_100g, gi_value,
   shelf_status, nutrition_source, created_by, updated_by)
SELECT '米粉（干）', 1, 80.0, 350.0, NULL, 1, 'MANUAL', 0, 0
FROM DUAL
WHERE NOT EXISTS (
  SELECT 1 FROM food_nutrition f WHERE f.food_name = '米粉（干）' AND f.is_deleted = 0
);
