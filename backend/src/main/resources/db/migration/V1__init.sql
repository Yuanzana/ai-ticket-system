-- ============================================================
-- V1：完整建表脚本（幂等：全部 IF NOT EXISTS）
--
-- 两种场景都能安全执行：
-- - 全新库：创建所有表并带上全部索引；
-- - 已有库（首次启用 Flyway 时自动 baseline 到版本 0）：表已存在则跳过，
--   新增的索引由 V2（Java 迁移，按 information_schema 判断）补齐。
-- ============================================================

CREATE TABLE IF NOT EXISTS `user` (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '用户ID',
    username    VARCHAR(50)  NOT NULL COMMENT '登录账号',
    password    VARCHAR(200) NOT NULL COMMENT '密码：PBKDF2 哈希；历史明文会在首次登录时自动升级',
    real_name   VARCHAR(50)  NULL COMMENT '真实姓名',
    role        VARCHAR(20)  NULL COMMENT '角色：employee/admin',
    create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户表';

CREATE TABLE IF NOT EXISTS ticket (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '工单ID',
    title           VARCHAR(200) NOT NULL COMMENT '标题',
    description     TEXT         NOT NULL COMMENT '故障描述',
    fault_type      VARCHAR(50)  NULL COMMENT 'AI识别故障类型',
    status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING/PROCESSING/RESOLVED/CLOSED',
    priority        VARCHAR(20)  NOT NULL DEFAULT 'MEDIUM' COMMENT '优先级：LOW/MEDIUM/HIGH/URGENT',
    submitter_id    BIGINT       NOT NULL COMMENT '提交人ID',
    assignee_id     BIGINT       NULL COMMENT '处理人ID',
    ai_suggestion   TEXT         NULL COMMENT 'AI处理建议',
    similar_tickets TEXT         NULL COMMENT '相似工单检索结果(JSON)',
    resolution      TEXT         NULL COMMENT '处理结果',
    ai_status       VARCHAR(16)  NOT NULL DEFAULT 'NONE' COMMENT 'AI分析状态：NONE/QUEUED/RUNNING/DONE/FAILED/SKIPPED',
    ai_error        VARCHAR(500) NULL COMMENT 'AI分析失败原因',
    ai_finished_at  DATETIME     NULL COMMENT 'AI分析完成时间',
    ai_attempt      INT          NOT NULL DEFAULT 0 COMMENT 'AI分析尝试次数',
    version         INT          NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
    create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_submitter (submitter_id),
    KEY idx_submitter_create (submitter_id, create_time),
    KEY idx_status_create (status, create_time),
    KEY idx_assignee (assignee_id),
    KEY idx_ai_status (ai_status, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '工单表';

CREATE TABLE IF NOT EXISTS knowledge (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '知识ID',
    title            VARCHAR(200) NOT NULL COMMENT '标题',
    content          TEXT         NOT NULL COMMENT '知识内容',
    category         VARCHAR(50)  NULL COMMENT '分类',
    vector_id        VARCHAR(64)  NULL COMMENT 'Milvus向量ID',
    content_hash     CHAR(64)     NULL COMMENT '已成功向量化的内容SHA-256，用于对账',
    vector_synced_at DATETIME     NULL COMMENT '最后向量同步成功时间',
    created_by       BIGINT       NULL COMMENT '创建人ID',
    create_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_knowledge_category (category),
    KEY idx_knowledge_create_time (create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '运维知识库表';

CREATE TABLE IF NOT EXISTS ticket_log (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    ticket_id   BIGINT       NOT NULL,
    from_status VARCHAR(20)  NULL,
    to_status   VARCHAR(20)  NOT NULL,
    operator_id BIGINT       NULL,
    remark      VARCHAR(500) NULL,
    create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_ticket_log_ticket (ticket_id, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '工单状态审计日志';

CREATE TABLE IF NOT EXISTS vector_task (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    knowledge_id BIGINT       NOT NULL,
    op           VARCHAR(16)  NOT NULL COMMENT 'UPSERT / DELETE',
    content_hash CHAR(64)     NULL,
    attempts     INT          NOT NULL DEFAULT 0,
    next_run_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error   VARCHAR(500) NULL,
    create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_vector_task_run (next_run_at, id),
    KEY idx_vector_task_kb (knowledge_id, op),
    UNIQUE KEY uk_vector_task_kb_op_hash (knowledge_id, op, content_hash)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '向量同步任务（Outbox）';
