-- =====================================================================
-- V132 饮食建议三层化：L2 整餐结构阈值 + L3 情境（餐前血糖）阈值与文案
--
-- 背景：单项标签只回答「这道菜该不该吃」，答不了「这一餐结构是否有问题」「此刻血糖适不适合吃」。
--      本迁移只加<b>配置行</b>（不改表结构、不改判定规则行），由
--      MealStructureEngine / MealStructureThresholds 读取，preview 响应新增
--      advices / structures / context 三个字段（见 API-CONTRACT.md）。
--
-- 口径（2026-12-08 产品确认）：
--   1) 主食过量 = 主食（category_code=1）合计克重 > 200g <b>或</b> 主食碳水/整餐碳水 ≥ 65%，取或；
--      已用近 30 天历史餐次回放校准（回放 SQL 与命中率结论见本文件末尾注释）。
--   2) 无蔬菜 = 没有 category_code=3 的项，且整餐碳水 > 30g（碳水太低的一餐不提示）。
--   3) 无蛋白质 = 没有 category_code ∈ (2,5,6) 的项，仅正餐判定（加餐不判结构）。
--   4) 加餐（非 breakfast/lunch/dinner 节点）只判单项风险标签，不做结构判定。
--   5) 餐前血糖 7.0 / 10.0 分两档，<b>按 diabetesType 分键</b>（0未填/1一型/2二型/3妊娠/4其他）；
--      当前各型默认值相同，仅为占位：glucose_threshold_pending_review=1，
--      <b>最终阈值须由内分泌医生逐型确认</b>（妊娠/1 型另配），医生给值后只改配置行与开关，不改代码。
--   6) 一切建议均为通用参考，每条建议的「依据」句都带免责声明「不构成医疗建议」。
-- =====================================================================

-- ---------- 1. 结构判定阈值 ----------
INSERT INTO meal_suitability_config (config_key, config_value, remark,
  created_by, updated_by, gmt_create, gmt_modified, deleted_at)
VALUES
  ('structure_staple_category_codes', '1',
   '主食大类（逗号分隔），用于主食克重/碳水占比合计', 0, 0, NOW(), NOW(), NULL),
  ('structure_veg_category_codes', '3',
   '蔬菜大类（逗号分隔），用于「有无蔬菜」判定', 0, 0, NOW(), NOW(), NULL),
  ('structure_protein_category_codes', '2,5,6',
   '蛋白质大类（肉蛋/奶/豆制品），用于「有无蛋白质」判定', 0, 0, NOW(), NOW(), NULL),
  ('structure_staple_weight_max_g', '200',
   '主食过量条件一：主食合计克重上限（含边界，>200g 即过量）', 0, 0, NOW(), NOW(), NULL),
  ('structure_staple_carb_ratio_max', '0.65',
   '主食过量条件二：主食碳水占整餐碳水比例上限（含边界，≥65% 即过量）；与条件一取或', 0, 0, NOW(), NOW(), NULL),
  ('structure_veg_required_carb_min_g', '30',
   '无蔬菜提示的整餐碳水门槛（碳水 >30g 才提示，避免清汤/小食被误判）', 0, 0, NOW(), NOW(), NULL),
  ('structure_low_confidence_threshold', '70',
   '低置信提示门槛（与识别链路 low-confidence-threshold 同义，独立成键）', 0, 0, NOW(), NOW(), NULL),
  ('glucose_threshold_pending_review', '1',
   '1=血糖阈值仍待内分泌医生按 diabetesType 确认（当前为默认值 7.0/10.0）', 0, 0, NOW(), NOW(), NULL),
  -- 餐前血糖：偏高（7.0 默认）
  ('glucose_premeal_warn_diabetes_0', '7.0', '餐前血糖「偏高」阈值：类型未填。待内分泌医生确认', 0, 0, NOW(), NOW(), NULL),
  ('glucose_premeal_warn_diabetes_1', '7.0', '餐前血糖「偏高」阈值：一型。待内分泌医生确认（另配）', 0, 0, NOW(), NOW(), NULL),
  ('glucose_premeal_warn_diabetes_2', '7.0', '餐前血糖「偏高」阈值：二型。待内分泌医生确认', 0, 0, NOW(), NOW(), NULL),
  ('glucose_premeal_warn_diabetes_3', '7.0', '餐前血糖「偏高」阈值：妊娠。待内分泌医生确认（另配）', 0, 0, NOW(), NOW(), NULL),
  ('glucose_premeal_warn_diabetes_4', '7.0', '餐前血糖「偏高」阈值：其他类型。待内分泌医生确认', 0, 0, NOW(), NOW(), NULL),
  -- 餐前血糖：过高（10.0 默认）
  ('glucose_premeal_high_diabetes_0', '10.0', '餐前血糖「过高」阈值：类型未填。待内分泌医生确认', 0, 0, NOW(), NOW(), NULL),
  ('glucose_premeal_high_diabetes_1', '10.0', '餐前血糖「过高」阈值：一型。待内分泌医生确认（另配）', 0, 0, NOW(), NOW(), NULL),
  ('glucose_premeal_high_diabetes_2', '10.0', '餐前血糖「过高」阈值：二型。待内分泌医生确认', 0, 0, NOW(), NOW(), NULL),
  ('glucose_premeal_high_diabetes_3', '10.0', '餐前血糖「过高」阈值：妊娠。待内分泌医生确认（另配）', 0, 0, NOW(), NOW(), NULL),
  ('glucose_premeal_high_diabetes_4', '10.0', '餐前血糖「过高」阈值：其他类型。待内分泌医生确认', 0, 0, NOW(), NOW(), NULL)
ON DUPLICATE KEY UPDATE
  config_value = VALUES(config_value), remark = VALUES(remark), gmt_modified = NOW(3);

-- ---------- 2. 结构建议文案（每条建议三段式：lead 结论 / action 怎么做） ----------
-- 依据句（reasonText）由服务端拼「依据：<数据句>。免责声明」，不落库，避免免责声明被配置改坏。
INSERT INTO meal_suitability_config (config_key, config_value, remark,
  created_by, updated_by, gmt_create, gmt_modified, deleted_at)
VALUES
  ('struct_glucose_high_lead',   '本餐餐前血糖过高（{glucose} mmol/L）', '建议主结论句（{glucose} 为餐前血糖值）', 0, 0, NOW(), NOW(), NULL),
  ('struct_glucose_high_action', '建议先与医生确认当餐安排，主食减量、先吃蔬菜与蛋白质', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_glucose_warn_lead',   '本餐餐前血糖偏高（{glucose} mmol/L）', '建议主结论句', 0, 0, NOW(), NOW(), NULL),
  ('struct_glucose_warn_action', '建议主食减量、先吃蔬菜和蛋白质，餐后按需复测', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_staple_over_lead',    '本餐主食偏多', '建议主结论句', 0, 0, NOW(), NOW(), NULL),
  ('struct_staple_over_action',  '建议主食减量，先吃蔬菜和蛋白质再吃主食', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_no_veg_lead',         '本餐缺少蔬菜', '建议主结论句', 0, 0, NOW(), NOW(), NULL),
  ('struct_no_veg_action',       '建议加一份绿叶菜，按「菜→蛋白质→主食」的顺序吃', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_no_protein_lead',     '本餐缺少蛋白质', '建议主结论句', 0, 0, NOW(), NOW(), NULL),
  ('struct_no_protein_action',   '建议加一个鸡蛋、一份豆制品或一杯牛奶', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_starch_veg_as_dish_lead',   '本餐把高淀粉蔬菜当成了菜', '建议主结论句', 0, 0, NOW(), NOW(), NULL),
  ('struct_starch_veg_as_dish_action', '建议把土豆、山药、藕等算进主食量，并相应减少主食', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_item_high_lead',      '本餐有 {itemCount} 项需要留意', '建议主结论句（{itemCount} 为项数）', 0, 0, NOW(), NOW(), NULL),
  ('struct_item_high_action',    '建议这些食物少量食用或换用升糖负担更低的版本', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_item_moderate_lead',  '本餐有 {itemCount} 项建议适量', '建议主结论句', 0, 0, NOW(), NOW(), NULL),
  ('struct_item_moderate_action', '建议控制这些食物的份量，并搭配蔬菜和蛋白质', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_info_missing_lead',   '本餐有 {itemCount} 项信息不足', '建议主结论句', 0, 0, NOW(), NOW(), NULL),
  ('struct_info_missing_action', '建议补充克重或改用食品库食物后再看结论', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_low_confidence_lead', '本餐有 {itemCount} 项识别待确认', '建议主结论句', 0, 0, NOW(), NOW(), NULL),
  ('struct_low_confidence_action', '建议先确认食物名称与份量，结论会更准确', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_balanced_lead',       '本餐结构较均衡', '建议主结论句', 0, 0, NOW(), NOW(), NULL),
  ('struct_balanced_action',     '保持蔬菜、蛋白质与主食的搭配即可', '建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_snack_risk_lead',     '本次加餐含需要留意的成分', '加餐轻量话术（只判风险标签，不做结构判定）', 0, 0, NOW(), NOW(), NULL),
  ('struct_snack_risk_action',   '建议少量食用，并注意与下一餐的间隔', '加餐建议动作句', 0, 0, NOW(), NOW(), NULL),
  ('struct_snack_ok_lead',       '本次加餐未见明显需要留意的成分', '加餐轻量话术', 0, 0, NOW(), NOW(), NULL),
  ('struct_snack_ok_action',     '注意与下一餐的间隔即可', '加餐建议动作句', 0, 0, NOW(), NOW(), NULL)
ON DUPLICATE KEY UPDATE
  config_value = VALUES(config_value), remark = VALUES(remark), gmt_modified = NOW(3);

-- =====================================================================
-- 3. 近 30 天回放校准记录（2026-12-08，sugar_health 本地库只读回放）
--
-- 回放口径：按 meal_record 聚合 meal_food_item（is_deleted=0），
--   staple_g   = Σ weight_g   WHERE category_code=1
--   staple_car = Σ carbs_g    WHERE category_code=1
--   total_car  = Σ carbs_g    （全餐）
--   ratio      = staple_car / total_car
--   命中 = staple_g > 200 OR (total_car > 0 AND ratio >= 0.65)
--
-- 样本：近 30 天（2026-11-08 ~ 2026-12-07）有明细的正餐 4 餐——
--   dinner 2026-11-16  主食 0g   占比 0.000  → 不命中
--   dinner 2026-11-23  主食 200g 占比 0.429  → 不命中（验证「>200g」而非 ≥200g 的边界）
--   dinner 2026-11-24  主食 100g 占比 0.407  → 不命中
--   dinner 2026-12-07  主食 120g 占比 0.976  → 命中（克重不超、占比超，验证「取或」第二条生效）
-- 阈值敏感性（同 4 餐）：200g|0.65 → 命中 1；150g|0.60 → 命中 2（明显偏噪）；250g|0.70 → 命中 1。
-- 结论：保持 200g + 0.65 取或。当前本地样本量小（4 餐），上线后需用真实用户近 30 天数据复跑同一回放，
--       若命中率超过 40%（提示过频）再调高阈值；阈值都是配置行，无需改代码。
-- =====================================================================
