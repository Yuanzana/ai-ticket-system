-- ============================================================
-- V3：种子账号（幂等：账号已存在则跳过）
-- 口令以 PBKDF2-HMAC-SHA256 哈希写入，不再使用明文。
--   employee / 123456     员工
--   employee2 / 123456    员工
--   admin / admin123      管理员
-- 首次部署后请尽快修改默认口令。
-- ============================================================

INSERT INTO `user` (id, username, password, real_name, role, create_time)
SELECT 1, 'employee', 'pbkdf2$120000$969Ia7aitRfmIECjB5zc/Q==$qeeGlxnshmh285catFBp02ZLHVY4Bh8p+oTWmyIxrac=', '张三', 'employee', NOW()
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM `user` WHERE username = 'employee');

INSERT INTO `user` (id, username, password, real_name, role, create_time)
SELECT 2, 'employee2', 'pbkdf2$120000$969Ia7aitRfmIECjB5zc/Q==$qeeGlxnshmh285catFBp02ZLHVY4Bh8p+oTWmyIxrac=', '李四', 'employee', NOW()
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM `user` WHERE username = 'employee2');

INSERT INTO `user` (id, username, password, real_name, role, create_time)
SELECT 3, 'admin', 'pbkdf2$120000$66RW5O651PZ2Cokpzbmw8Q==$Ch258UpKjp290io3F+veKV0A/tqOhPffoC9r7bV1JLA=', '王五', 'admin', NOW()
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM `user` WHERE username = 'admin');
