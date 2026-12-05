-- ============================================================
-- V6 · 第二阶段：工单全文检索索引
--
-- 用 MySQL 自带 FULLTEXT + ngram 分词（中文按 2 字切分），不引入 ES：
-- 单机部署下足够覆盖「按关键词找历史工单」，且没有额外组件要运维。
-- 注意：ngram 要求 MySQL 5.7.6+/8.0；建索引在 44 行规模上是瞬时的，
--       数据量大时应改用 pt-online-schema-change 或低峰期执行。
-- ============================================================
ALTER TABLE ticket
    ADD FULLTEXT KEY ft_title_desc (title, description) WITH PARSER ngram;
