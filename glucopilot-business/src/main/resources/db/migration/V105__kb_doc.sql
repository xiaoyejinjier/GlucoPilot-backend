-- V105：知识库文档身份表 kb_doc。
--
-- 为什么「身份」与「内容」分成两张表（决策 D3）：
--   已发布的医学/说明书文档，改一个字也必须重新审核；而重审期间线上版本不能撤。
--   单行表无法同时表达「线上版本」与「待审版本」，所以拆成
--   kb_doc（身份：doc_code 稳定引用、标题、类目、风险级别）
--   + kb_doc_version（内容与治理：正文来源、审核状态、有效期、版本号）。
--   顺带解决三件事：回滚（把上一版重新置 PUBLISHED）、留档（ARCHIVED 而不是删）、
--   引用稳定（chunk 引用挂在 doc_id 上，不随版本变）。
--
-- 为什么 is_deleted 采用「逻辑删除 + 唯一键含 is_deleted」：
--   与仓库既有约定一致（uk_* 必须含 is_deleted，否则删掉一个 doc_code 后再建同名文档会撞唯一键）。
--
-- 为什么 risk_level 在身份上而不是版本上：
--   风险级别决定「谁能签发」，它是文档的固有属性；同一篇文档的版本之间改级别是罕见事件，
--   真要改就随新版本一起走审核（应用层校验），不必为它多一份历史。
--
-- 字符集不写 COLLATE：跟随库里既有的 utf8mb4 默认排序规则，避免与其他表 JOIN 时出现
-- 「Illegal mix of collations」。doc_code 的大小写不敏感唯一性在这里是可接受的语义。

CREATE TABLE IF NOT EXISTS kb_doc (
    id           BIGINT UNSIGNED  NOT NULL AUTO_INCREMENT,
    doc_code     VARCHAR(64)      NOT NULL COMMENT '稳定外部引用（如 product-manual）；可改内容不可改它',
    category     VARCHAR(20)      NOT NULL COMMENT 'MEDICAL 医学指南 / PRODUCT 产品说明书',
    title        VARCHAR(200)     NOT NULL COMMENT '展示标题（改标题也要走新版本）',
    risk_level   VARCHAR(4)       NOT NULL DEFAULT 'L1' COMMENT 'L1 低 / L2 中 / L3 高（决定谁能签）',
    priority     TINYINT UNSIGNED NOT NULL DEFAULT 100 COMMENT '重排先验：数字小者优先（手册 100、FAQ 200）',
    remark       VARCHAR(255)     NULL,
    created_by   BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_create   DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by   BIGINT UNSIGNED  NOT NULL DEFAULT 0,
    gmt_modified DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted_by   BIGINT UNSIGNED  NULL,
    deleted_at   DATETIME(3)      NULL,
    is_deleted   TINYINT UNSIGNED NOT NULL DEFAULT 0,
    CONSTRAINT pk_kbd_id PRIMARY KEY (id),
    CONSTRAINT uk_kbd_code UNIQUE (doc_code, is_deleted),
    KEY idx_kbd_cat (category, is_deleted),
    CONSTRAINT chk_kbd_cat CHECK (category IN ('MEDICAL', 'PRODUCT')),
    CONSTRAINT chk_kbd_risk CHECK (risk_level IN ('L1', 'L2', 'L3')),
    CONSTRAINT chk_kbd_del CHECK (is_deleted IN (0, 1)),
    -- 删除三件套必须同时成立：这是仓库里所有带逻辑删除表的一致口径
    CONSTRAINT chk_kbd_del_consistent CHECK (
        (is_deleted = 0 AND deleted_at IS NULL AND deleted_by IS NULL)
        OR (is_deleted = 1 AND deleted_at IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='知识库文档身份（内容与治理在 kb_doc_version）';
