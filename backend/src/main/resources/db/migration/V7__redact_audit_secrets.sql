-- ============================================================
-- V7：清洗 audit_log 中已落库的明文口令
--
-- 背景（安全事件）：登录接口标注了 @AuditLog，而 AuditAspect 的参数摘要此前
-- 对方法参数**原样** JSON 序列化，没有任何字段级过滤。LoginRequest 带 password 字段，
-- 于是每一次登录尝试（含失败）的明文口令都被写进 audit_log.detail，
-- 并可通过「审计日志」页的「参数摘要」列、管理端 GET /api/audit、
-- 以及 Agent 的 sql_readonly_query（SELECT * FROM audit_log）读取。
--
-- 代码侧已在 AuditAspect.summarize 里补上递归脱敏（见 AuditAspectTest），
-- 本迁移负责清洗**已经落库**的历史数据。
--
-- 为什么整列置空而不是只替换 password 字段：
--   1. detail 可能已被 2000 字符截断成非法 JSON，无法安全地做 JSON_SET；
--   2. 登录审计的关键信息（谁、什么时候、从哪个 IP、成功与否）都在
--      actor_id / actor_name / action / result / ip / create_time 列里，
--      detail 里只剩用户名副本，清掉不损失审计价值。
--
-- 幂等：只影响 detail 非空的行，重复执行结果一致。
--
-- ⚠ 清洗不能撤销已发生的泄露：历史数据库备份、只读账号 ticket_ro 拉走的数据、
--   以及导出过的 CSV 里仍可能含明文口令。部署本迁移后应同时：
--   1. 通知全部用户修改口令（现在有 POST /api/user/password 可用）；
--   2. 轮换 ticket_ro 账号口令；
--   3. 清理或加密旧备份。
-- ============================================================

-- 1) 登录动作：参数摘要里只可能有用户名副本，直接置空
UPDATE audit_log
SET detail = NULL
WHERE action = 'user.login'
  AND detail IS NOT NULL;

-- 2) 兜底：任何动作的 detail 只要出现 password 键名，一律置空
--    （防御历史版本里其它可能记录口令的入口，例如改密接口曾被误加 @AuditLog）
UPDATE audit_log
SET detail = NULL
WHERE detail IS NOT NULL
  AND (detail LIKE '%"password"%'
       OR detail LIKE '%"passwd"%'
       OR detail LIKE '%"oldPassword"%'
       OR detail LIKE '%"newPassword"%'
       OR detail LIKE '%"userToken"%'
       OR detail LIKE '%"secret"%'
       OR detail LIKE '%"token"%');
