-- 知识库版本：缓存"最近一次解析 + 人工修订"后的块序列。
--
-- 为什么需要这一列（与设计文档的一处偏差，已同步到设计文档 §8.5）：
--   原本只规划了 kb_doc_version.parsed_revision / edited 两个标记位，隐含假设
--   "每次预览都重新解析、块级编辑重放在原文之上"。实际有两处走不通：
--     1) 块级编辑是"就地修正"（改错字、把假标题降级、合并跨页断行），
--        它没有可回放的语义基（原文没变，改的是解析结果，不是文档）；
--     2) 每次打开预览都重解析 30MB PDF，运营翻页三次就是三次全量解析。
--   所以把块序列物化成一列 JSON：解析或编辑后覆盖写，parsed_revision +1 作为并发版本号，
--   PUT block-edits 带 baseRevision 做乐观锁（落后即 409）。
--
-- 可重建性：这列是"派生物"，随时可以用原文重新解析填回来（代价是丢掉人工修订）。
--   正因为它可重建，才不需要做成独立表、也不需要参与 Flyway 之外的任何一致性约束。
--
-- 大小：单篇按 500~900 块、平均 120 字估算约 150KB，MEDIUMTEXT（16MB）足够；
--   超过 MAX_BYTES(30MB) 的原文在解析入口就被拒，不会走到这里。

SET @has_blocks_json := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'kb_doc_version'
       AND COLUMN_NAME = 'blocks_json'
);

SET @ddl := IF(@has_blocks_json = 0,
    'ALTER TABLE kb_doc_version ADD COLUMN blocks_json MEDIUMTEXT NULL COMMENT ''最近一次解析+人工修订后的块序列（JSON 数组），可由原文重建'' AFTER parsed_by',
    'DO 0');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
