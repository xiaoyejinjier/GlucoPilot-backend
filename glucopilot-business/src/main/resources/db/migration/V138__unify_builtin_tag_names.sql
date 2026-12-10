-- =====================================================================
-- V138 统一内置标签展示名（对齐历史口径）
--
-- 背景：V128 种子里 ADDED_SUGAR / FRIED / HIGH_FAT_PROTEIN 的 tag_name 带
--      “ / 补充说明”，比代码历史短名更长。二期起标签名一律读 food_tag，
--      沿用长名会让小程序归因卡片“隐性改名”。这里改回历史短名，并同步
--      copy_tpl 中的名称表述，避免同一标签两种写法。
-- 影响：只改字典文本，不动 tag_code / 优先级 / 食物归属 / 规则；
--      历史餐次快照（meal_food_item.tag_codes）存的是编码，读取时按新字典取名。
-- =====================================================================

UPDATE food_tag
SET tag_name = '添加糖',
    copy_tpl = '检测到添加糖（{foodNames}），这类成分常见于餐后上升较快的餐次。',
    gmt_modified = NOW(3)
WHERE tag_code = 'ADDED_SUGAR';

UPDATE food_tag
SET tag_name = '油炸',
    copy_tpl = '检测到油炸成分（{foodNames}），可能使餐后血糖延迟升高并持续较久。',
    gmt_modified = NOW(3)
WHERE tag_code = 'FRIED';

UPDATE food_tag
SET tag_name = '高蛋白',
    copy_tpl = '该餐含高蛋白成分（{foodNames}），可能解释餐后血糖延迟升高或持续偏高。',
    gmt_modified = NOW(3)
WHERE tag_code = 'HIGH_FAT_PROTEIN';
