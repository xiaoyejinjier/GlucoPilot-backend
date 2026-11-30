-- 医院原始单据为本人私有健康档案，不进入公开问诊广场。
CREATE TABLE hospital_health_record (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT UNSIGNED NOT NULL,
    media_id BIGINT UNSIGNED NOT NULL,
    title VARCHAR(80) NOT NULL,
    hospital VARCHAR(120) NOT NULL DEFAULT '',
    doctor_name VARCHAR(50) NOT NULL DEFAULT '',
    visit_date DATE NOT NULL,
    record_text TEXT NOT NULL,
    client_request_id VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_hospital_record_request(user_id, client_request_id),
    KEY idx_hospital_record_date(user_id, visit_date, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE media_file DROP CHECK chk_mf_biz;
ALTER TABLE media_file ADD CONSTRAINT chk_mf_biz CHECK(biz_type IN (1,2,3,4,5,6,7,8,9,10));
