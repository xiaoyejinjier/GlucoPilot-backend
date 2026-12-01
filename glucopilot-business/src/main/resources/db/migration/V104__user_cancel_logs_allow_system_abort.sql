-- 放开 user_cancel_logs.action_type 的 SYSTEM_ABORT 枚举
--
-- 背景：Worker 到期执行清理时会二次校验资产；若仍存在未结清资产，走 abort()：
--       先 CAS 把账号回滚到 pre_status、再把凭据置 FAILED、最后写一条 SYSTEM_ABORT 审计
--       （见 AccountCancellationWorker#abort）。V95 的 chk_ucl_action 只允许
--       APPLY / USER_RECOVER / ADMIN_RECOVER / SYSTEM_PURGE，这条审计必然被 CHECK 拦下；
--       写入处 catch 了异常，所以账号状态回滚仍然正确，但审计永久缺失、无法事后追溯"谁撤销了注销"。
--
-- 口径：纯约束放宽，不改数据、不改状态机、不新增枚举语义（SYSTEM_ABORT 一直是实体常量与前端已知值）。
--      已有四类事件不受影响；本文件先 DROP 再 ADD，重复执行结果一致。
ALTER TABLE user_cancel_logs
    DROP CHECK chk_ucl_action;

ALTER TABLE user_cancel_logs
    ADD CONSTRAINT chk_ucl_action CHECK (action_type IN
        ('APPLY', 'USER_RECOVER', 'ADMIN_RECOVER', 'SYSTEM_PURGE', 'SYSTEM_ABORT'));
