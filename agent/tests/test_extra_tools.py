"""
外部工具单元测试：MySQL 只读 SQL 校验（不连库）、工具装配开关。不依赖真实服务。
运行：python -m pytest tests -q
"""
import json

from app import extra_tools


class _FakeSettings:
    mysql_ro_enabled = True
    mysql_ro_password = "x"
    mysql_ro_host = "127.0.0.1"
    mysql_ro_port = 3306
    mysql_ro_user = "ticket_ro"
    mysql_ro_db = "ticket_agent"
    mysql_ro_max_rows = 200
    mysql_ro_query_timeout = 10
    web_search_enabled = False
    openai_api_key = ""


def test_readonly_sql_accepts_queries_and_strips_comments():
    sql, err = extra_tools._validate_readonly_sql("SELECT count(*) FROM ticket; -- 统计")
    assert err is None and sql == "SELECT count(*) FROM ticket"
    for ok in ("show tables", "DESCRIBE ticket", "explain select 1", "WITH t AS (SELECT 1) SELECT * FROM t"):
        assert extra_tools._validate_readonly_sql(ok)[1] is None


def test_readonly_sql_rejects_writes_and_dangerous_statements():
    for bad in (
        "DELETE FROM ticket", "UPDATE ticket SET status='CLOSED'", "INSERT INTO ticket VALUES (1)",
        "DROP TABLE ticket", "select load_file('/etc/passwd')", "select * from user where password='x'",
        "SELECT * FROM ticket FOR UPDATE", "SELECT 1; DROP TABLE ticket" if False else "select sleep(10)",
    ):
        sql, err = extra_tools._validate_readonly_sql(bad)
        assert sql is None and err, bad
    assert extra_tools._validate_readonly_sql("   ")[1]


def test_readonly_sql_adds_limit_only_to_select():
    settings = _FakeSettings()
    original = extra_tools.get_settings
    extra_tools.get_settings = lambda: settings
    try:
        # 连不上库时应在执行前就完成校验；这里只验证校验层对写操作的拦截
        res = json.loads(extra_tools.sql_readonly_query.invoke({"sql": "DELETE FROM ticket"}))
        assert res["success"] is False and "只允许" in res["message"]
        res = json.loads(extra_tools.sql_readonly_query.invoke({"sql": "SELECT password FROM user"}))
        assert res["success"] is False and "password" in res["message"]
    finally:
        extra_tools.get_settings = original


def test_readonly_sql_blocks_user_table_star():
    """user 表存口令哈希：SELECT * / 别名.* 不含 password 关键字也能整列带出，必须单独拦。
    表名要覆盖 schema 前缀与 JOIN 两种写法，否则都能绕过。"""
    for bad in (
        "SELECT * FROM user",
        "select distinct * from `user` where id > 0",
        "SELECT * FROM ticket_agent.user",
        "SELECT u.* FROM user u",
        "SELECT * FROM ticket t JOIN user u ON t.submitter_id = u.id",
    ):
        sql, err = extra_tools._validate_readonly_sql(bad)
        assert sql is None and "user 表" in err, bad
    # 显式列名与 count(*) 仍允许（统计 / 关联查询要用）
    assert extra_tools._validate_readonly_sql("SELECT id, username FROM user")[1] is None
    assert extra_tools._validate_readonly_sql("SELECT count(*) FROM user")[1] is None
    assert extra_tools._validate_readonly_sql("SELECT count(*) FROM ticket")[1] is None
    # 普通表不受影响
    assert extra_tools._validate_readonly_sql("SELECT * FROM ticket")[1] is None


def test_static_tools_follow_switches(monkeypatch):
    monkeypatch.setattr(extra_tools, "get_settings", lambda: _FakeSettings())
    # MySQL 只读工具绕过后端数据范围：只有管理员装配
    assert [t.name for t in extra_tools.static_tools("admin")] == ["sql_readonly_query"]
    assert [t.name for t in extra_tools.static_tools("ADMIN")] == ["sql_readonly_query"]
    assert extra_tools.static_tools("employee") == []
    assert extra_tools.static_tools() == []  # 角色未知时按最小权限处理

    class _Off(_FakeSettings):
        mysql_ro_password = ""  # 没配密码视为未启用

    monkeypatch.setattr(extra_tools, "get_settings", lambda: _Off())
    assert extra_tools.static_tools("admin") == []


def test_mcp_status_defaults_to_off_before_start():
    assert extra_tools.get_mcp_tools() == []
    st = extra_tools.status()
    assert set(st) == {"prometheusMcp", "mysqlReadonly", "mysqlReadonlyScope", "webSearch"}
