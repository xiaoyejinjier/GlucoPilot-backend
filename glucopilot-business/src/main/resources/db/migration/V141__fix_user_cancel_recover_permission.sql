-- =============================================================================
--   修复 user:cancel:recover 权限菜单缺失。
--
--   根因：V95 选用 menu_id=2040 插入「取消用户注销」按钮权限，但该编号已被
--   doctor 模块的「医生账号」(doctor:account:manage, parent_id=2036) 占用。
--   V95 的幂等条件 NOT EXISTS (menu_id=2040) 使 INSERT 被**静默跳过**
--   (flyway success=1, 无报错)，导致：
--     - sys_menu 无 perms='user:cancel:recover' 行；
--     - sys_role_menu 无授权行，super_admin 角色成员调用
--       POST /admin/v1/users/{id}/cancellation/recover 全部 403，
--       仅内置 admin(*:*:*) 可用。
--
--   修复：
--     1. 以 menu_id=2051（当前 MAX+1，2000-2050 段已占满，见 V114 注释）
--        补插权限菜单；幂等依据改为 perms 而非 menu_id，杜绝同类静默跳过；
--     2. 授予 super_admin（与 V95 原始意图一致，不扩大范围）；
--     3. 不修改 V95（已发布迁移纪律）。
-- =============================================================================

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name,
                      is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT 2051, '取消用户注销', 2009, 3, '', NULL, NULL, '', 1, 0, 'F', '0', '0',
       'user:cancel:recover', '#', 'migration', NOW(),
       'V141 补插：V95 因 menu_id=2040 被医生账号占用而静默跳过'
 WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'user:cancel:recover');

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
  FROM sys_role r
  CROSS JOIN sys_menu m
 WHERE r.role_key = 'super_admin'
   AND m.perms = 'user:cancel:recover'
   AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = r.role_id AND rm.menu_id = m.menu_id);
