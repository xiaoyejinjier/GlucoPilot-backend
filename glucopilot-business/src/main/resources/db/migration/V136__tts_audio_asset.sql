-- =====================================================================
-- V136 语音播报（TTS）：合成资产表 + 用户偏好两列
--
-- 背景：AI 回答目前只有文字，产品要求补「播报」。播报音频是可重建的派生资源，
--      不需要进 chat_message；但同一段回答（模板句、复诊提醒）在人群里重复度很高，
--      合成一次存下来重复播报就是 0 成本、0 延迟，所以单独建资产表 + 对象存储索引。
--
-- 版本说明：本文件原为 V135，与同事的 V135__grant_consultation_menu_to_super_admin.sql
--      撞号（Flyway 启动直接报 "Found more than one migration with version 135"），
--      因此后移为 V136 并把分段所需的 seg_no / segment_count 一起带上。
--
-- 口径：
--   1) asset_key = sha256(段文本 | 音色 | 模型 | 格式)，同一段话同一音色只合成一次；
--      长回答按 120 字在句末切段（ai.speech.tts.segment-chars），每段各有自己的键；
--   2) status: 0 生成中（先插行占位，靠唯一键做单飞）/ 1 就绪 / 2 失败；
--   3) 音频本体在对象存储（key 形如 tts/2026/12/<assetKey>.mp3），本表只存索引；
--   4) 用户偏好：tts_auto_play 默认 0（默认不自动出声），tts_voice 为空表示用服务端默认音色。
-- =====================================================================

CREATE TABLE IF NOT EXISTS tts_audio_asset (
  id             BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT COMMENT '资产ID',
  asset_key      CHAR(64)         NOT NULL COMMENT '段文本+音色+模型+格式的 SHA-256',
  storage_key    VARCHAR(255)     NOT NULL DEFAULT '' COMMENT '对象存储键，生成中为空',
  voice_code     VARCHAR(40)      NOT NULL COMMENT '音色编码',
  model_code     VARCHAR(60)      NOT NULL COMMENT 'TTS 模型编码',
  char_count     INT UNSIGNED     NOT NULL DEFAULT 0 COMMENT '本段参与合成的字符数',
  seg_no         SMALLINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '该段在整条回答中的序号，从 0 开始',
  segment_count  SMALLINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '整条回答共分几段',
  status         TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0生成中 1就绪 2失败',
  hit_count      INT UNSIGNED     NOT NULL DEFAULT 0 COMMENT '缓存命中次数',
  last_hit_at    DATETIME(3)      NULL COMMENT '最近一次命中时间',
  created_by     BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '创建人',
  gmt_create     DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  updated_by     BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '更新人',
  gmt_modified   DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '修改时间',
  deleted_by     BIGINT UNSIGNED  NULL COMMENT '删除人',
  deleted_at     DATETIME(3)      NULL COMMENT '删除时间',
  is_deleted     TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
  CONSTRAINT pk_tta_id PRIMARY KEY (id),
  UNIQUE KEY uk_tta_key (asset_key, is_deleted),
  CONSTRAINT chk_tta_status CHECK (status IN (0, 1, 2))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '语音播报合成资产（缓存索引，音频在对象存储）';

-- 已经按旧 V135 建过表的库（开发库就是）：补两个分段列。
SET @has_seg_no := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'tts_audio_asset' AND COLUMN_NAME = 'seg_no');

SET @ddl := IF(@has_seg_no = 0,
  'ALTER TABLE tts_audio_asset ADD COLUMN seg_no SMALLINT UNSIGNED NOT NULL DEFAULT 0 COMMENT ''该段在整条回答中的序号，从 0 开始'' AFTER char_count',
  'DO 0');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_segment_count := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'tts_audio_asset' AND COLUMN_NAME = 'segment_count');

SET @ddl := IF(@has_segment_count = 0,
  'ALTER TABLE tts_audio_asset ADD COLUMN segment_count SMALLINT UNSIGNED NOT NULL DEFAULT 1 COMMENT ''整条回答共分几段'' AFTER seg_no',
  'DO 0');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_tts_auto_play := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_setting' AND COLUMN_NAME = 'tts_auto_play');

SET @ddl := IF(@has_tts_auto_play = 0,
  'ALTER TABLE user_setting ADD COLUMN tts_auto_play TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT ''语音自动播报 0关1开'' AFTER notify_news',
  'DO 0');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_tts_voice := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_setting' AND COLUMN_NAME = 'tts_voice');

SET @ddl := IF(@has_tts_voice = 0,
  'ALTER TABLE user_setting ADD COLUMN tts_voice VARCHAR(40) NULL COMMENT ''播报音色编码，空表示用服务端默认'' AFTER tts_auto_play',
  'DO 0');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
