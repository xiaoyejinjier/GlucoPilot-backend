-- V116：审阅权限落位——待审队列页 + 把「查看/发布」授给医生角色
--
-- 为什么要单独一页而不是在文档列表里筛：
--   医生的工作方式是"今天有什么要我审"，不是"翻到某篇文档去看它的状态"。
--   队列按提交时间正序、排除自己提交的，语义与"文档列表的一个筛选"完全不同。
--
-- 为什么授给医生角色（role_key='doctor'）而不是运营：
--   审阅链条要求「提交人 ≠ 审阅人」。运营已经拿到 ai:kb:manage（能提交），
--   如果再给他们 ai:kb:admin，这条规则在角色层面就形同虚设，只剩服务层兜底。
--   按 role_key 查而不是写死 role_id：角色 id 在不同环境可能不同。
--
-- 幂等：先 UPDATE（便于修文案重放）再 NOT EXISTS 插入。

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name,
                      is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT 2048, '知识库审阅', 0, 20, '/ai/kb/reviews', NULL, NULL, '', 1, 0, 'C', '0', '0',
       'ai:kb:admin', 'View', 'migration', NOW(),
       '待审队列：通过 / 驳回（审阅人须为已认证医生且非提交人）'
 WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 2048);

UPDATE sys_menu
   SET menu_name = '知识库审阅', path = '/ai/kb/reviews', perms = 'ai:kb:admin',
       icon = 'View', visible = '0', status = '0'
 WHERE menu_id = 2048;

-- 医生：看得到文档与解析预览（2045）、能审阅发布（2047）、有队列入口（2048）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
FROM sys_role r
JOIN sys_menu m ON m.menu_id IN (2045, 2047, 2048)
WHERE r.role_key = 'doctor'
  AND r.del_flag = '0'
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = r.role_id AND rm.menu_id = m.menu_id
  );
