-- ============================================================
-- V5 · 第二阶段：RBAC 权限点 / 组织架构 / 操作审计
--
-- 兼容性原则：
--   * 保留 user.role（admin/employee）不变，现有 @SaCheckRole 与 data-scope 逻辑照常工作；
--   * 权限点是「加法」：新增的管理端接口用 @SaCheckPermission 控制，老接口行为不变；
--   * user.dept_id 可为空，表示未分配部门（此时部门数据范围不生效）。
-- ============================================================

-- ---------- 组织架构 ----------
CREATE TABLE IF NOT EXISTS department (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '部门ID',
    name        VARCHAR(64) NOT NULL COMMENT '部门名称',
    parent_id   BIGINT      NULL COMMENT '上级部门ID（空=根）',
    create_time DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_parent (parent_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '部门';

ALTER TABLE user
    ADD COLUMN dept_id BIGINT NULL COMMENT '所属部门',
    ADD KEY idx_dept (dept_id);

-- ---------- 权限点与角色授权 ----------
CREATE TABLE IF NOT EXISTS permission (
    id     BIGINT       NOT NULL AUTO_INCREMENT,
    code   VARCHAR(64)  NOT NULL COMMENT '权限编码，如 ticket:update',
    name   VARCHAR(100) NOT NULL COMMENT '名称',
    module VARCHAR(32)  NOT NULL COMMENT '所属模块',
    PRIMARY KEY (id),
    UNIQUE KEY uk_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '权限点';

CREATE TABLE IF NOT EXISTS role_permission (
    role            VARCHAR(32) NOT NULL COMMENT '角色（与 user.role 同值域）',
    permission_code VARCHAR(64) NOT NULL COMMENT '权限编码',
    PRIMARY KEY (role, permission_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '角色-权限';

-- ---------- 操作审计 ----------
CREATE TABLE IF NOT EXISTS audit_log (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    actor_id    BIGINT      NULL COMMENT '操作人ID（系统/匿名为空）',
    actor_name  VARCHAR(64) NULL COMMENT '操作人账号',
    action      VARCHAR(64) NOT NULL COMMENT '动作，如 ticket.update',
    target_type VARCHAR(32) NULL COMMENT '对象类型',
    target_id   VARCHAR(64) NULL COMMENT '对象ID',
    result      VARCHAR(16) NOT NULL DEFAULT 'SUCCESS' COMMENT 'SUCCESS / FAIL',
    ip          VARCHAR(64) NULL,
    detail      TEXT        NULL COMMENT '参数摘要（已截断）',
    create_time DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_actor (actor_id, create_time),
    KEY idx_action (action, create_time),
    KEY idx_target (target_type, target_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '操作审计';

-- ---------- 种子：权限点 ----------
INSERT INTO permission (code, name, module) VALUES
    ('ticket:read',    '查看工单',     'ticket'),
    ('ticket:create',  '提交工单',     'ticket'),
    ('ticket:update',  '处理/流转工单', 'ticket'),
    ('ticket:export',  '导出工单',     'ticket'),
    ('knowledge:read', '查看知识库',   'knowledge'),
    ('knowledge:write','编辑知识库',   'knowledge'),
    ('audit:read',     '查看审计日志', 'audit'),
    ('rbac:read',      '查看角色权限', 'rbac'),
    ('rbac:write',     '修改角色权限', 'rbac');

-- 角色授权：admin 全量，employee 只给自助类权限
INSERT INTO role_permission (role, permission_code) VALUES
    ('admin', 'ticket:read'), ('admin', 'ticket:create'), ('admin', 'ticket:update'),
    ('admin', 'ticket:export'), ('admin', 'knowledge:read'), ('admin', 'knowledge:write'),
    ('admin', 'audit:read'), ('admin', 'rbac:read'), ('admin', 'rbac:write'),
    ('employee', 'ticket:read'), ('employee', 'ticket:create'), ('employee', 'knowledge:read');

-- 默认部门：把现有用户挂到「总部」，便于后续启用部门数据范围
INSERT INTO department (id, name, parent_id) VALUES (1, '总部', NULL);
UPDATE user SET dept_id = 1 WHERE dept_id IS NULL;
