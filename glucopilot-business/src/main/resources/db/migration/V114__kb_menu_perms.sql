-- 知识库管理端：菜单与权限点（最小闭环：上传 → 解析预览 → 提交 → 审阅通过 → 发布入库）
--
-- 三个权限点的分工（后端只认权限串，不认角色）：
--   ai:kb:view    看列表、看解析预览、看切片预览（只读）
--   ai:kb:manage  建文档、上传新版本、解析、块级修订、提交审阅
--   ai:kb:admin   审阅通过/驳回、发布、下架（能改变"对外可见"这件事）
--
-- 为什么把"审阅通过"也放在 ai:kb:admin 而不是复用 ai:kb:manage：
--   发布是唯一让内容进入检索面的动作，能改写它的人必须比"编写内容的人"少。
--   医生身份（consultation_doctor）与提交人不同，这条业务约束在服务层校验，
--   权限点只负责"你有没有资格做这个动作"——两者是正交的，不能互相替代。
--
-- 授予：运营（role_id=2）拿 view + manage；admin 不授予任何角色（默认只超管），
--   需要时在角色管理里手工勾选。超管不插 sys_role_menu：它的权限来自 *:*:* 短路分支，
--   插行只会制造第二个真相源。
--
-- 菜单号 2045–2047 避开已占用的 2000–2013、2020–2027、2030–2035、2040–2044。
-- 全部按 menu_id 做幂等守卫（先 UPDATE 再条件 INSERT，便于修文案时重放）。

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name,
                      is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT 2045, 'AI 知识库', 0, 19, '/ai/kb', NULL, NULL, '', 1, 0, 'C', '0', '0',
       'ai:kb:view', 'Collection', 'migration', NOW(),
       '知识库文档列表与解析预览（只读）'
 WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 2045);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name,
                      is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT 2046, '知识库编辑', 2045, 1, '', NULL, NULL, '', 1, 0, 'F', '0', '0',
       'ai:kb:manage', '#', 'migration', NOW(),
       '建文档 / 上传版本 / 解析 / 块级修订 / 提交审阅'
 WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 2046);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name,
                      is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT 2047, '知识库发布', 2045, 2, '', NULL, NULL, '', 1, 0, 'F', '0', '0',
       'ai:kb:admin', '#', 'migration', NOW(),
       '审阅通过 / 驳回 / 发布入库 / 下架（能改变对外可见性）'
 WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 2047);

-- 运营：可以维护内容，但不能自己拍板发布。
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 2, 2045 FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM sys_role_menu WHERE role_id = 2 AND menu_id = 2045);

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 2, 2046 FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM sys_role_menu WHERE role_id = 2 AND menu_id = 2046);
