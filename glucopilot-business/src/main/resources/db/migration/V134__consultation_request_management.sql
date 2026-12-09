-- 求助编辑删除不修改接诊、问诊单和账本；删除保留原数据及操作记录。
ALTER TABLE consultation_request
    ADD COLUMN is_deleted TINYINT NOT NULL DEFAULT 0,
    ADD COLUMN updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3);

CREATE TABLE consultation_request_change (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    consultation_id BIGINT UNSIGNED NOT NULL,
    actor_id BIGINT UNSIGNED NOT NULL,
    actor_role VARCHAR(8) NOT NULL,
    action VARCHAR(8) NOT NULL,
    request_version BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_case_change(consultation_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='问诊求助修改删除操作记录';

INSERT INTO sys_menu(menu_name,parent_id,order_num,path,menu_type,visible,status,perms,icon,create_by,create_time)
SELECT '问诊管理',p.menu_id,3,'/doctor-management/requests','C','0','0','doctor:case:manage','ChatLineSquare','migration',NOW()
FROM sys_menu p WHERE p.path='/doctor-management'
AND NOT EXISTS(SELECT 1 FROM sys_menu m WHERE m.perms='doctor:case:manage');

-- 只授予管理员；医生角色即使手动获得菜单仍受服务端admin角色校验限制。
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms='doctor:case:manage'
WHERE r.role_key='admin' AND r.del_flag='0'
AND NOT EXISTS(SELECT 1 FROM sys_role_menu x WHERE x.role_id=r.role_id AND x.menu_id=m.menu_id);
