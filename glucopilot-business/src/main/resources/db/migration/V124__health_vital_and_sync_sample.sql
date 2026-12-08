-- 多体征：用户可见主表 + 同步流水快照。不改 glucose_record / device_sync_sample。

CREATE TABLE health_vital_record (
  id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '体征记录ID',
  user_id           BIGINT UNSIGNED NOT NULL COMMENT 'C 端用户ID',
  device_id         BIGINT UNSIGNED NULL COMMENT 'user_device.id，可空',
  provider          VARCHAR(32)     NOT NULL COMMENT '厂商编码',
  metric_type       VARCHAR(16)     NOT NULL COMMENT 'BP/HR/SPO2/WEIGHT/SLEEP',
  record_date       DATE            NOT NULL COMMENT '业务日期 Asia/Shanghai',
  recorded_at       DATETIME(3)     NOT NULL COMMENT '测量/结算时间',
  systolic          DECIMAL(5,1)    NULL COMMENT '收缩压 mmHg',
  diastolic         DECIMAL(5,1)    NULL COMMENT '舒张压 mmHg',
  hr_bpm            DECIMAL(5,1)    NULL COMMENT '心率 bpm',
  spo2_pct          DECIMAL(5,1)    NULL COMMENT '血氧 %',
  weight_kg         DECIMAL(5,1)    NULL COMMENT '体重 kg',
  bmi               DECIMAL(4,1)    NULL COMMENT 'BMI',
  body_fat_pct      DECIMAL(4,1)    NULL COMMENT '体脂率 %',
  sleep_total_min   INT UNSIGNED    NULL COMMENT '睡眠总分钟',
  sleep_deep_min    INT UNSIGNED    NULL COMMENT '深睡分钟',
  sleep_rem_min     INT UNSIGNED    NULL COMMENT 'REM 分钟',
  sleep_light_min   INT UNSIGNED    NULL COMMENT '浅睡分钟',
  sleep_awake_min   INT UNSIGNED    NULL COMMENT '清醒分钟',
  external_id       VARCHAR(128)    NULL COMMENT '厂商侧稳定ID',
  is_primary        TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '当日该指标主源 0否1是',
  created_by        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '创建人',
  gmt_create        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  updated_by        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '更新人',
  gmt_modified      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '修改时间',
  deleted_by        BIGINT UNSIGNED NULL COMMENT '删除人',
  deleted_at        DATETIME(3)     NULL COMMENT '删除时间',
  is_deleted        TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
  CONSTRAINT pk_hvr PRIMARY KEY (id),
  UNIQUE KEY uk_hvr_user_metric_ext (user_id, metric_type, external_id),
  KEY idx_hvr_user_date_metric (user_id, record_date, metric_type),
  KEY idx_hvr_user_device_time (user_id, device_id, recorded_at),
  CONSTRAINT chk_hvr_metric CHECK (metric_type IN ('BP', 'HR', 'SPO2', 'WEIGHT', 'SLEEP')),
  CONSTRAINT chk_hvr_primary CHECK (is_primary IN (0, 1)),
  CONSTRAINT chk_hvr_del CHECK (is_deleted IN (0, 1)),
  CONSTRAINT chk_hvr_del_consistent CHECK (
    (is_deleted = 0 AND deleted_at IS NULL AND deleted_by IS NULL)
    OR (is_deleted = 1 AND deleted_at IS NOT NULL)
  ),
  CONSTRAINT chk_hvr_bp CHECK (
    metric_type <> 'BP'
    OR (systolic IS NOT NULL AND diastolic IS NOT NULL)
  ),
  CONSTRAINT chk_hvr_hr CHECK (metric_type <> 'HR' OR hr_bpm IS NOT NULL),
  CONSTRAINT chk_hvr_spo2 CHECK (metric_type <> 'SPO2' OR spo2_pct IS NOT NULL),
  CONSTRAINT chk_hvr_weight CHECK (metric_type <> 'WEIGHT' OR weight_kg IS NOT NULL),
  CONSTRAINT chk_hvr_sleep CHECK (metric_type <> 'SLEEP' OR sleep_total_min IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='用户健康体征记录（非血糖）';

CREATE TABLE device_sync_vital_sample (
  id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '快照ID',
  sync_log_id       BIGINT UNSIGNED NOT NULL COMMENT 'device_sync_log.id',
  user_id           BIGINT UNSIGNED NOT NULL COMMENT 'C 端用户ID',
  device_id         BIGINT UNSIGNED NOT NULL COMMENT 'user_device.id',
  metric_type       VARCHAR(16)     NOT NULL COMMENT 'BP/HR/SPO2/WEIGHT/SLEEP',
  recorded_at       DATETIME(3)     NOT NULL COMMENT '样本时间',
  systolic          DECIMAL(5,1)    NULL COMMENT '收缩压 mmHg',
  diastolic         DECIMAL(5,1)    NULL COMMENT '舒张压 mmHg',
  hr_bpm            DECIMAL(5,1)    NULL COMMENT '心率 bpm',
  spo2_pct          DECIMAL(5,1)    NULL COMMENT '血氧 %',
  weight_kg         DECIMAL(5,1)    NULL COMMENT '体重 kg',
  bmi               DECIMAL(4,1)    NULL COMMENT 'BMI',
  body_fat_pct      DECIMAL(4,1)    NULL COMMENT '体脂率 %',
  sleep_total_min   INT UNSIGNED    NULL COMMENT '睡眠总分钟',
  sleep_deep_min    INT UNSIGNED    NULL COMMENT '深睡分钟',
  sleep_rem_min     INT UNSIGNED    NULL COMMENT 'REM 分钟',
  sleep_light_min   INT UNSIGNED    NULL COMMENT '浅睡分钟',
  sleep_awake_min   INT UNSIGNED    NULL COMMENT '清醒分钟',
  created_by        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '创建人',
  gmt_create        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  updated_by        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '更新人',
  gmt_modified      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '修改时间',
  deleted_by        BIGINT UNSIGNED NULL COMMENT '删除人',
  deleted_at        DATETIME(3)     NULL COMMENT '删除时间',
  is_deleted        TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '逻辑删除 0否1是',
  CONSTRAINT pk_dsvs PRIMARY KEY (id),
  KEY idx_dsvs_sync_log (sync_log_id),
  KEY idx_dsvs_device_time (device_id, recorded_at),
  CONSTRAINT chk_dsvs_metric CHECK (metric_type IN ('BP', 'HR', 'SPO2', 'WEIGHT', 'SLEEP')),
  CONSTRAINT chk_dsvs_del CHECK (is_deleted IN (0, 1)),
  CONSTRAINT chk_dsvs_del_consistent CHECK (
    (is_deleted = 0 AND deleted_at IS NULL AND deleted_by IS NULL)
    OR (is_deleted = 1 AND deleted_at IS NOT NULL)
  )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='设备同步体征样本快照';
