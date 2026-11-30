-- 健康档案补充字段：出生日期（年龄唯一数据源）、血型、居住地、职业
-- 归属 profile.health 域（user_health 表）；格式与范围校验在应用层（DTO + AgeCalculator），数据库不建 CHECK（与 V12/V59 风格一致）。
-- birth_date 仅年月精度时存当月 1 日；birth_precision 由服务端按 birth_date 格式派生（YYYY-MM=0 / YYYY-MM-DD=1）。
-- age 列保留为冗余缓存/历史兼容，不作为读取权威；对外输出以 birth_date 实时计算。
ALTER TABLE user_health
    ADD COLUMN birth_date      DATE NULL COMMENT '出生日期，唯一数据源；仅年月精度时存当月1日' AFTER diagnosed_ym,
    ADD COLUMN birth_precision TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '生日精度 0仅年月 1年月日' AFTER birth_date,
    ADD COLUMN blood_type      TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '血型 0未知1A2B3AB4O' AFTER age,
    ADD COLUMN residence       VARCHAR(64) NULL COMMENT '居住地' AFTER blood_type,
    ADD COLUMN occupation      VARCHAR(32) NULL COMMENT '职业' AFTER residence;
