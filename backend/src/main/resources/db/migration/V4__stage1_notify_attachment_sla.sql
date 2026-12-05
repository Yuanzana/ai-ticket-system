-- ============================================================
-- V4 · 第一阶段：通知中心 / 工单附件 / SLA 与告警来源
--
-- 保持既有表结构不变，只做「加列 + 新表」，旧数据无需迁移：
--   * ticket.sla_due_at 为 NULL 表示历史工单不参与 SLA 计算；
--   * source 默认 MANUAL，external_key 为空表示非告警建单。
-- ============================================================

-- ---------- 站内通知 ----------
CREATE TABLE IF NOT EXISTS notification (
    id          BIGINT        NOT NULL AUTO_INCREMENT COMMENT '通知ID',
    user_id     BIGINT        NOT NULL COMMENT '接收人',
    ticket_id   BIGINT        NULL COMMENT '关联工单（可空）',
    type        VARCHAR(32)   NOT NULL COMMENT 'ASSIGNED/STATUS_CHANGED/SLA_BREACHED',
    title       VARCHAR(200)  NOT NULL COMMENT '标题',
    content     VARCHAR(1000) NULL COMMENT '正文',
    read_flag   TINYINT       NOT NULL DEFAULT 0 COMMENT '0 未读 / 1 已读',
    create_time DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_user_unread (user_id, read_flag, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '站内通知';

-- ---------- 工单附件 ----------
CREATE TABLE IF NOT EXISTS ticket_attachment (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '附件ID',
    ticket_id    BIGINT       NOT NULL COMMENT '工单ID',
    filename     VARCHAR(255) NOT NULL COMMENT '原始文件名',
    content_type VARCHAR(100) NULL COMMENT 'MIME 类型',
    size_bytes   BIGINT       NOT NULL COMMENT '字节数',
    storage_path VARCHAR(500) NOT NULL COMMENT '存储相对路径',
    uploader_id  BIGINT       NOT NULL COMMENT '上传人',
    create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '上传时间',
    PRIMARY KEY (id),
    KEY idx_ticket (ticket_id, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '工单附件';

-- ---------- 工单：SLA 与告警来源 ----------
ALTER TABLE ticket
    ADD COLUMN sla_due_at   DATETIME     NULL COMMENT '解决时限（按优先级计算，历史数据为空）',
    ADD COLUMN sla_breached TINYINT      NOT NULL DEFAULT 0 COMMENT '是否已超时（0 否 / 1 是）',
    ADD COLUMN source       VARCHAR(20)  NOT NULL DEFAULT 'MANUAL' COMMENT '来源：MANUAL / ALERT',
    ADD COLUMN external_key VARCHAR(128) NULL COMMENT '外部幂等键（告警指纹），用于告警去重',
    ADD KEY idx_sla (sla_breached, sla_due_at),
    ADD KEY idx_external_key (external_key);
