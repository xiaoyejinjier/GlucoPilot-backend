-- V135: V134 使用 role_key=admin，但当前部署的最高权限角色为 super_admin。
-- 为超级管理员补齐问诊管理菜单权限；已存在关联时不重复插入。
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
FROM sys_role r
JOIN sys_menu m ON m.perms = 'doctor:case:manage'
WHERE r.role_key = 'super_admin'
  AND r.del_flag = '0'
  AND NOT EXISTS (
      SELECT 1
      FROM sys_role_menu x
      WHERE x.role_id = r.role_id
        AND x.menu_id = m.menu_id
  );
