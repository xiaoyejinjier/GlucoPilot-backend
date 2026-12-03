-- V117：给 kb_doc 加「受众」维度（audience）。
--
-- 背景：医学知识库的同一个主题，对「小程序用户」和「医生」需要不同形态的内容。
-- 用户侧要的是「能读懂、不越界成诊疗建议」的短文；医生侧要的是「原文、数据、证据等级、
-- 研究方法」——后者如果混进用户对话的检索池，模型会把「A 级证据支持二甲双胍为一线用药」
-- 原样引用给患者，那是对象错位，比答不出来更糟。所以在身份表上打一个受众标记，
-- 检索侧强制过滤，而不是等模型自觉。
--
-- 为什么三值而不是布尔：
--   USER   只给用户（产品说明书、患者教育短文）
--   DOCTOR 只给医生（指南原文、共识、说明书全文）
--   BOTH   两边都能用（如「低血糖 15-15 法则」这种既专业又不危险的事实条目）
-- 布尔会逼着把 BOTH 硬归到某一边，将来要做「医生侧检索」时得再改一次。
--
-- 为什么放在 kb_doc（身份）而不是 kb_doc_version（版本）：
--   受众是「这篇文档是写给谁看的」，不随每次修订变化；放在版本表会让同一篇文档的
--   不同版本可能受众不同，检索时按版本过滤就成了「同一文档时而可见时而不可见」。
--   同一篇要同时服务两类读者时，正确做法是拆成两篇（doc_code 不同），而不是一个文档
--   挂两个受众——因为两边的正文写法本来就不同。
--
-- 为什么用幂等写法：与 V112 同理，各环境列状态不一致，必须可重复执行。
-- 注意 ADD CONSTRAINT 没有 IF NOT EXISTS，只能先查 information_schema.TABLE_CONSTRAINTS。

DROP PROCEDURE IF EXISTS add_kb_doc_audience;

DELIMITER $$
CREATE PROCEDURE add_kb_doc_audience()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_doc' AND COLUMN_NAME = 'audience'
    ) THEN
        ALTER TABLE kb_doc
            ADD COLUMN audience VARCHAR(16) NOT NULL DEFAULT 'USER'
                COMMENT '受众：USER 只给用户 / DOCTOR 只给医生 / BOTH 两边都用（检索侧强制过滤）'
                AFTER risk_level;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_doc' AND CONSTRAINT_NAME = 'chk_kbd_audience'
    ) THEN
        ALTER TABLE kb_doc
            ADD CONSTRAINT chk_kbd_audience CHECK (audience IN ('USER','DOCTOR','BOTH'));
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_doc' AND INDEX_NAME = 'idx_kbd_audience'
    ) THEN
        ALTER TABLE kb_doc ADD KEY idx_kbd_audience (audience, is_deleted);
    END IF;
END$$
DELIMITER ;

CALL add_kb_doc_audience();

DROP PROCEDURE add_kb_doc_audience;

-- 存量数据全部是此前建立的医学文档，默认 USER 是安全的：
-- 它们的正文都是面向患者的摘要式内容，没有收录指南原文。
