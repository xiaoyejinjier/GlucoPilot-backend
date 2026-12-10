# 本地提醒迁移编号对齐

## 2026-12-10 本机问诊迁移 V128 → V134

- 适用情况：本机开发库已成功执行 `V128__consultation_request_management.sql`，校验值为 `179311912`；当前GitHub相同内容的脚本为 `V134__consultation_request_management.sql`，校验值一致。当前V128为独立的食品标签迁移，不能用repair将两份不同SQL视为同一迁移。
- 处理前停止后端并完整备份，先在空库和备份恢复副本验证。核对所有已执行脚本的校验值，确认问诊字段、操作记录表和菜单已存在，且食品迁移未被部分执行。
- 仅将旧问诊历史行的version由128改为134、script改为对应V134文件名，保留checksum、安装顺序、执行时间和业务数据。在本次独立迁移进程临时允许outOfOrder，补齐GitHub的V128～V133和V135共7项；不修改应用的常规Flyway配置。
- 本机已完成上述对齐。默认outOfOrder=false验证通过，共139项迁移、无待执行项、当前版本V135；146张受保护业务表的原有字段数据指纹一致，包括问诊、订单、钱包及资金流水。食品参考数据、适食规则、配置和角色菜单按GitHub迁移更新。
- 完整备份与本机验证记录保存于工作区 `.tmp/align-consultation-20261210/`，不随源码提交。该操作只针对符合以上前置条件的开发库，其他环境应先独立核对历史，不直接复制迁移记录。

## 旧提醒迁移对齐说明

合并前，个人开发分支曾使用V53建立user_reminder_read；组员先发布的远端V53至V55用于AI权限、翻译和审计菜单。合并后保留已经发布的V53至V55，将提醒建表脚本顺延为V56，将仅补缺失GI的数据脚本顺延为V57。

## 新数据库及未执行旧提醒V53的数据库

使用当前代码正常启动，Flyway依次执行迁移即可。不要修改已发布的V1至V55，也不要手工创建空的迁移历史或复制其他人的历史记录。

## 已执行旧提醒V53的开发数据库

适用条件必须同时满足：flyway_schema_history中版本53的script是V53__user_reminder_reads.sql；checksum与当前V56__user_reminder_reads.sql的解析校验和完全一致；迁移成功且user_reminder_read表已存在。若版本53是AI权限脚本，此流程不适用。

1. 先完整备份数据库，在独立验证库恢复备份。记录原历史行，不重新执行提醒建表。
2. 仅对校验通过的那一条历史登记，将version从53对齐为56、script改为V56__user_reminder_reads.sql。checksum、执行时间、安装顺序及实际提醒数据保持原样；发现其他历史分歧时停止，不用repair掩盖差异。
3. 在验证库使用本次单独的Flyway运行，临时允许outOfOrder，补齐尚未执行的远端53至55并执行57。前置校验仅允许预期的pending状态，不忽略checksum或失败迁移。
4. 恢复默认outOfOrder=false后再次validate，确认没有待迁移项，再对比核心业务表。验证通过后才对原开发库执行同样操作。

当前工作区开发库已完成上述备份、验证与对齐，57项迁移按默认配置验证通过，14张核心业务表校验和未改变。此处记录迁移冲突处理，不要求更改应用的常规Flyway配置，也不要求在其他数据库无条件执行相同操作。

## 2026-12-08 同步 origin/main：体征/评测/餐食迁移编号收口

两条分支曾对同一批脚本各自重排版本号，合并后出现 V122、V124、V125、V126 重号。收口原则：远端已发布的编号不动，个人分支新增脚本顺延。

- 保留远端：`V122__health_vital_and_sync_sample`、`V123__device_sync_sample_user_device_time_idx`、`V124__kb_eval_cases_seed`、`V125__kb_eval_cases_expanded`、`V126__ai_model_embedding_dim`。
- 本地新增顺延：`food_tag_attribution` 122→127、`tag_suitability_rules` 123→128、`food_library_promote_dinner_items` 128→129、`meal_composition` 129→130、`meal_structure_advices` 130→131。仅改文件名，内容与 checksum 不变。
- 已按旧编号执行过的本地开发库，只对齐 `flyway_schema_history.version`（rank 126–134），description / checksum / 执行时间保持不变。
- 本地库已到 V131，而远端新增的 V126 低于本地最新版本，因此仅在本机 `application-local.yaml`（已 gitignore）临时开启 `spring.flyway.out-of-order`；V126 执行完成后可删除该行，常规配置仍保持 `out-of-order=false`。
