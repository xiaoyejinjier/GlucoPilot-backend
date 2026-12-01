-- V112：个人健康档案的补充字段与两张附表（知识库第一类库的落点）。
--
-- 背景：知识库的三类库里，「个人健康档案」不走向量检索，走「结构化投影 + 工具读」。
-- 理由是 top-k 召回与「必须全给」相反（漏掉一行用药就是临床风险）、embedding 有损
-- （「无过敏」与「过敏」向量极近、数值与时间被抹平）、以及敏感个人信息不该进 embedding 服务。
-- 所以这里的改动只有两件事：把摘要需要的字段补齐、把「不可结构化的自述」与「变更审计」落表。
--
-- 为什么这些字段之前没有：V12/V59/V103 建表时只覆盖了「糖尿病类型、诊断年月、身高体重、
-- 控糖目标、用药与运动（自由文本）」，没考虑过要让模型读。缺的正是摘要里最该出现的
-- 过敏史、并发症、家族史、烟酒、妊娠状态。
--
-- 为什么用幂等写法（information_schema + 存储过程）：V103 已经动过这张表，各环境
-- （本地 H2 之外、dev、prod）当前列状态不一致；这样任何库都能重复执行。
--
-- 为什么 smoking/alcohol/pregnancy 用编码而不是中文：摘要要做「有/无/未填」的确定性序列化，
-- 中文值会漂（「不吸烟」「无」「从来没抽过」），编码稳定且可枚举。
--
-- 两张附表分工：
--   user_health_note   用户自述里无法结构化的部分（"去年做过胆囊切除"），按类型归档；
--   user_health_change 档案字段的变更审计（谁在什么时候把 medication 从 A 改成 B），
--                      它是「冲突裁决 USER > ADMIN > OCR > DEVICE」与「>90 天标较早」的依据。

DROP PROCEDURE IF EXISTS add_column_if_missing_user_health_kb;

DELIMITER $$
CREATE PROCEDURE add_column_if_missing_user_health_kb()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_health' AND COLUMN_NAME = 'allergy_history'
    ) THEN
        ALTER TABLE user_health
            ADD COLUMN allergy_history VARCHAR(500) NULL COMMENT '过敏史（药物/食物），自由文本' AFTER occupation;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_health' AND COLUMN_NAME = 'complications'
    ) THEN
        ALTER TABLE user_health
            ADD COLUMN complications VARCHAR(500) NULL COMMENT '并发症/合并症' AFTER allergy_history;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_health' AND COLUMN_NAME = 'family_history'
    ) THEN
        ALTER TABLE user_health
            ADD COLUMN family_history VARCHAR(500) NULL COMMENT '家族史' AFTER complications;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_health' AND COLUMN_NAME = 'smoking_status'
    ) THEN
        ALTER TABLE user_health
            ADD COLUMN smoking_status VARCHAR(16) NULL COMMENT 'NEVER/CURRENT/FORMER' AFTER family_history;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_health' AND COLUMN_NAME = 'alcohol_status'
    ) THEN
        ALTER TABLE user_health
            ADD COLUMN alcohol_status VARCHAR(16) NULL COMMENT 'NEVER/OCCASIONAL/REGULAR' AFTER smoking_status;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_health' AND COLUMN_NAME = 'pregnancy_status'
    ) THEN
        ALTER TABLE user_health
            ADD COLUMN pregnancy_status VARCHAR(16) NULL COMMENT 'NONE/PREGNANT/LACTATING（无关填 NONE）' AFTER alcohol_status;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_health' AND COLUMN_NAME = 'profile_updated_at'
    ) THEN
        ALTER TABLE user_health
            ADD COLUMN profile_updated_at DATETIME(3) NULL COMMENT '档案最后一次有效修改（>90 天在摘要里标「较早」）' AFTER pregnancy_status;
    END IF;
END $$

DELIMITER ;

CALL add_column_if_missing_user_health_kb();
DROP PROCEDURE IF EXISTS add_column_if_missing_user_health_kb;

CREATE TABLE IF NOT EXISTS user_health_note (
    id           BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    user_id      BIGINT UNSIGNED  NOT NULL,
    note_type    VARCHAR(20)      NOT NULL COMMENT 'GENERAL/MEDICATION/ALLERGY/SYMPTOM/SURGERY',
    content      VARCHAR(1000)    NOT NULL,
    source       VARCHAR(16)      NOT NULL DEFAULT 'USER' COMMENT 'USER/DOCTOR/OCR',
    created_by   BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_create   DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by   BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_modified DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted_by   BIGINT UNSIGNED  NULL,
    deleted_at   DATETIME(3)      NULL,
    is_deleted   TINYINT UNSIGNED NOT NULL DEFAULT 0,
    CONSTRAINT pk_uhn_id PRIMARY KEY (id),
    KEY idx_uhn_user (user_id, gmt_create),
    CONSTRAINT chk_uhn_type CHECK (note_type IN ('GENERAL', 'MEDICATION', 'ALLERGY', 'SYMPTOM', 'SURGERY')),
    CONSTRAINT chk_uhn_src CHECK (source IN ('USER', 'DOCTOR', 'OCR')),
    CONSTRAINT chk_uhn_del CHECK (is_deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='用户健康补充说明（不可结构化的自述）';

CREATE TABLE IF NOT EXISTS user_health_change (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id       BIGINT UNSIGNED NOT NULL,
    field_code    VARCHAR(32)     NOT NULL COMMENT '与档案字段注册表一致的稳定编码',
    old_value     VARCHAR(500)    NULL,
    new_value     VARCHAR(500)    NULL,
    change_source VARCHAR(16)     NOT NULL COMMENT 'USER/ADMIN/OCR/DOCTOR',
    changed_by    BIGINT UNSIGNED NOT NULL DEFAULT 0,
    gmt_create    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_uhc_id PRIMARY KEY (id),
    KEY idx_uhc_user (user_id, gmt_create),
    CONSTRAINT chk_uhc_src CHECK (change_source IN ('USER', 'ADMIN', 'OCR', 'DOCTOR'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='用户健康档案字段变更审计（只追加）';
