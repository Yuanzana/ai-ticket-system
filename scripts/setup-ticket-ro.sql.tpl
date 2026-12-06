-- ============================================================
-- 创建 / 加固 Agent 用的只读账号 ticket_ro
--
-- 背景（安全加固）：ticket_ro 此前是 `GRANT SELECT ON {{DB_NAME}}.*`，
-- 可以读到 user.password（PBKDF2 哈希）与 audit_log 全表。Agent 侧的 SQL 校验器
-- 虽然拦了 `SELECT * FROM user` 与 password 关键字，但那是应用层防线 ——
-- 一旦校验器被绕过，或有人拿这个账号直连数据库，口令哈希就能被拖走。
--
-- 这里把防线下沉到数据库：user 表只给列级授权，password 列物理不可读。
-- 即使应用层校验全部失效，也拿不到口令哈希。
--
-- 幂等：可重复执行（CREATE USER IF NOT EXISTS + REVOKE/GRANT 覆盖式授权）。
--
-- 用法（推荐走脚本，会自动生成随机口令并打印需要写进 agent/.env 的值）：
--   powershell -ExecutionPolicy Bypass -File scripts\setup-ticket-ro.ps1
--
-- 手工执行时把 {{TICKET_RO_PASSWORD}} 换成本机生成的随机口令：
--   python -c "import secrets;print(secrets.token_hex(24))"
-- ============================================================

CREATE USER IF NOT EXISTS 'ticket_ro'@'%' IDENTIFIED BY '{{TICKET_RO_PASSWORD}}';
ALTER USER 'ticket_ro'@'%' IDENTIFIED BY '{{TICKET_RO_PASSWORD}}';

-- 先撤掉可能存在的整库授权（老环境是 GRANT SELECT ON {{DB_NAME}}.*）
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'ticket_ro'@'%';

-- 业务表：整表只读
GRANT SELECT ON {{DB_NAME}}.audit_log          TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.department         TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.flyway_schema_history TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.knowledge          TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.notification       TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.permission         TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.role_permission    TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.ticket             TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.ticket_attachment  TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.ticket_log         TO 'ticket_ro'@'%';
GRANT SELECT ON {{DB_NAME}}.vector_task        TO 'ticket_ro'@'%';

-- user 表：列级授权，**不含 password**
-- 关联查询（ticket.submitter_id → user.id）与按角色统计仍然可用。
GRANT SELECT (id, username, real_name, role, create_time, dept_id)
    ON {{DB_NAME}}.user TO 'ticket_ro'@'%';

FLUSH PRIVILEGES;

-- 自检：应看到 11 条整表授权 + 1 条 user 列级授权（列清单里没有 password）
SHOW GRANTS FOR 'ticket_ro'@'%';
