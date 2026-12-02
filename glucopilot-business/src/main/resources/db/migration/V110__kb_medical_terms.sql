-- V110：医学关键信息词表 kb_medical_terms。
--
-- 用途只有一个：块级编辑时判断「这段有没有被动到医学关键信息」（决策 D12）。
-- 不参与检索、不参与审核流转、不进 PG。
--
-- 校验方式不是「禁止出现」，而是「编辑前后集合必须一致」：
--   对块文本做三次扫描 —— 数字后紧跟 UNIT 词、DRUG/METRIC 词命中、ACTION 词（停药/换药/加量/减量）命中
--   —— 得到集合 A（编辑前）与 B（编辑后）；A ≠ B 则 422 MEDICAL_TEXT_LOCKED。
--   这样运营能改错别字与断句，但改不动「2mg」这类会伤到人的信息。
--
-- 为什么建表而不是写死常量：这是可运营的数据（新药上市、单位补充、指南改指标名），
-- 运营应当能自己维护，而不是每次发版。
--
-- 首批投放的是「最小可用集」：7 个单位 + 6 个用药动作 + 常见指标 + 常见降糖药通用名。
-- 后续按指南目录补到 200 条左右。INSERT IGNORE 保证重复执行安全。

CREATE TABLE IF NOT EXISTS kb_medical_terms (
    id           BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    term         VARCHAR(64)      NOT NULL COMMENT '词本身，如 格列美脲 / mg / HbA1c / 停药',
    term_type    VARCHAR(16)      NOT NULL COMMENT 'DRUG 药名 / UNIT 单位 / METRIC 指标 / ACTION 用药动作',
    note         VARCHAR(200)     NULL COMMENT '来源或备注（如「2023 版指南第 4 章」）',
    is_enabled   TINYINT UNSIGNED NOT NULL DEFAULT 1,
    created_by   BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_create   DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by   BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_modified DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT pk_kbmt_id PRIMARY KEY (id),
    CONSTRAINT uk_kbmt_term_type UNIQUE (term, term_type),
    KEY idx_kbmt_type (term_type, is_enabled),
    CONSTRAINT chk_kbmt_type CHECK (term_type IN ('DRUG', 'UNIT', 'METRIC', 'ACTION')),
    CONSTRAINT chk_kbmt_enabled CHECK (is_enabled IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='医学关键信息词表：只用于块级编辑的「关键信息集合不变」校验';

INSERT IGNORE INTO kb_medical_terms (term, term_type, note) VALUES
    ('mg', 'UNIT', '毫克'),
    ('g', 'UNIT', '克'),
    ('ml', 'UNIT', '毫升'),
    ('IU', 'UNIT', '国际单位'),
    ('mmol/L', 'UNIT', '毫摩尔每升'),
    ('mg/dL', 'UNIT', '毫克每分升'),
    ('%', 'UNIT', '百分比（HbA1c 等）'),

    ('停药', 'ACTION', '用药动作：停用'),
    ('换药', 'ACTION', '用药动作：更换'),
    ('加量', 'ACTION', '用药动作：增加剂量'),
    ('减量', 'ACTION', '用药动作：减少剂量'),
    ('服用', 'ACTION', '用药动作：口服'),
    ('注射', 'ACTION', '用药动作：皮下/肌肉注射'),

    ('HbA1c', 'METRIC', '糖化血红蛋白'),
    ('糖化血红蛋白', 'METRIC', 'HbA1c 中文名'),
    ('空腹血糖', 'METRIC', 'FPG'),
    ('餐后血糖', 'METRIC', 'PPG / 2hPG'),
    ('随机血糖', 'METRIC', NULL),
    ('OGTT', 'METRIC', '口服葡萄糖耐量试验'),
    ('C肽', 'METRIC', '胰岛功能'),
    ('胰岛素抵抗', 'METRIC', NULL),
    ('肌酐', 'METRIC', '肾功能'),
    ('eGFR', 'METRIC', '估算肾小球滤过率'),
    ('尿微量白蛋白', 'METRIC', '糖尿病肾病筛查'),
    ('尿白蛋白肌酐比', 'METRIC', 'UACR'),
    ('LDL-C', 'METRIC', '低密度脂蛋白胆固醇'),
    ('HDL-C', 'METRIC', '高密度脂蛋白胆固醇'),
    ('甘油三酯', 'METRIC', NULL),
    ('总胆固醇', 'METRIC', NULL),
    ('血压', 'METRIC', NULL),
    ('BMI', 'METRIC', '体质指数'),
    ('TIR', 'METRIC', '目标范围内时间（CGM）'),

    ('二甲双胍', 'DRUG', '双胍类'),
    ('格列美脲', 'DRUG', '磺脲类'),
    ('格列齐特', 'DRUG', '磺脲类'),
    ('格列吡嗪', 'DRUG', '磺脲类'),
    ('格列本脲', 'DRUG', '磺脲类'),
    ('瑞格列奈', 'DRUG', '格列奈类'),
    ('那格列奈', 'DRUG', '格列奈类'),
    ('西格列汀', 'DRUG', 'DPP-4 抑制剂'),
    ('利格列汀', 'DRUG', 'DPP-4 抑制剂'),
    ('沙格列汀', 'DRUG', 'DPP-4 抑制剂'),
    ('达格列净', 'DRUG', 'SGLT2 抑制剂'),
    ('恩格列净', 'DRUG', 'SGLT2 抑制剂'),
    ('卡格列净', 'DRUG', 'SGLT2 抑制剂'),
    ('阿卡波糖', 'DRUG', 'α-糖苷酶抑制剂'),
    ('伏格列波糖', 'DRUG', 'α-糖苷酶抑制剂'),
    ('吡格列酮', 'DRUG', 'TZD'),
    ('罗格列酮', 'DRUG', 'TZD'),
    ('利拉鲁肽', 'DRUG', 'GLP-1 受体激动剂'),
    ('司美格鲁肽', 'DRUG', 'GLP-1 受体激动剂'),
    ('度拉糖肽', 'DRUG', 'GLP-1 受体激动剂'),
    ('甘精胰岛素', 'DRUG', '长效胰岛素'),
    ('地特胰岛素', 'DRUG', '长效胰岛素'),
    ('德谷胰岛素', 'DRUG', '长效胰岛素'),
    ('门冬胰岛素', 'DRUG', '速效胰岛素'),
    ('赖脯胰岛素', 'DRUG', '速效胰岛素'),
    ('人胰岛素', 'DRUG', '短效/中效'),
    ('低血糖', 'METRIC', '安全红线相关术语'),
    ('酮症酸中毒', 'METRIC', '急性并发症');
