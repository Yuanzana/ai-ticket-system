-- ============================================================
-- ticket_agent 数据库初始化脚本（最终版：仅 user 一张表）
-- 执行方式：mysql -uroot -p --default-character-set=utf8mb4 < ticket_agent_init.sql
--
-- 注意：后端已内置 Flyway（db/migration/V1~V3），全新环境只需创建空库并启动后端即可自动建表；
--       本脚本仅用于「不启动后端也要先有账号」的场景，口令为 PBKDF2 哈希。
--       employee / 123456，employee2 / 123456，admin / admin123
-- ============================================================
CREATE DATABASE IF NOT EXISTS ticket_agent DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

USE ticket_agent;

CREATE TABLE IF NOT EXISTS user (
    id          BIGINT(20)  NOT NULL AUTO_INCREMENT COMMENT '用户ID',
    username    VARCHAR(50) NOT NULL COMMENT '登录账号',
    password    VARCHAR(200) NOT NULL COMMENT '密码：PBKDF2 哈希；历史明文会在首次登录时自动升级',
    real_name   VARCHAR(50) NULL COMMENT '真实姓名',
    role        VARCHAR(20) NULL COMMENT '角色：employee/admin',
    create_time DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户表';

-- 初始数据（幂等）
INSERT INTO user (id, username, password, real_name, role, create_time)
SELECT 1, 'employee', 'pbkdf2$120000$969Ia7aitRfmIECjB5zc/Q==$qeeGlxnshmh285catFBp02ZLHVY4Bh8p+oTWmyIxrac=', '张三', 'employee', NOW()
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM user WHERE username = 'employee');
INSERT INTO user (id, username, password, real_name, role, create_time)
SELECT 2, 'employee2', 'pbkdf2$120000$969Ia7aitRfmIECjB5zc/Q==$qeeGlxnshmh285catFBp02ZLHVY4Bh8p+oTWmyIxrac=', '李四', 'employee', NOW()
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM user WHERE username = 'employee2');
INSERT INTO user (id, username, password, real_name, role, create_time)
SELECT 3, 'admin', 'pbkdf2$120000$66RW5O651PZ2Cokpzbmw8Q==$Ch258UpKjp290io3F+veKV0A/tqOhPffoC9r7bV1JLA=', '王五', 'admin', NOW()
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM user WHERE username = 'admin');
