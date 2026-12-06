"""
对话 Agent 的外部工具（与用户身份无关，进程级复用）。三组能力，都可按 .env 独立关闭：

1. Prometheus（MCP，只读）
   经 langchain-mcp-adapters 以 stdio 拉起 prometheus-mcp-server，持久会话在 FastAPI 启动时建立、
   关闭时释放。server 跑在 uvx 的隔离环境里（它依赖 starlette 1.x，装进本项目 venv 会和
   FastAPI 0.115 冲突）。只把白名单内的 5 个只读工具暴露给模型。
   ⚠ 会话绑定在启动它的事件循环上，所以对话接口必须是 async，工具调用才跑在同一个 loop。
2. MySQL 只读查询（原生 @tool + pymysql）
   生态里维护最好的 MySQL MCP（benborla）是 Node 实现，本机没有全局 Node，这里用原生工具等价替代：
   专用只读账号 + 会话 READ ONLY + 语句白名单 + 自动 LIMIT + 超时，三重保险。
3. 联网搜索 / 读网页（DeepSeek Search & Fetch API）
   与 LLM 共用同一个 Key，按成功请求计费；本进程每小时限额，防止模型失控刷接口。

任一组件不可用都只记日志 / 健康检查里可见，不影响原有 4 个工单工具。
"""
import json
import logging
import re
import shutil
import sys
import time
from collections import deque
from contextlib import AsyncExitStack
from datetime import timedelta
from pathlib import Path

import pymysql
import requests
from langchain_core.tools import BaseTool, tool

from app.config import get_settings

logger = logging.getLogger(__name__)

# ============================================================
# 1. Prometheus（MCP）
# ============================================================
_mcp_tools: list[BaseTool] = []
_mcp_status: dict[str, str] = {}          # server -> off / loading / ok(n tools) / error: ...
_mcp_stack: AsyncExitStack | None = None


def _resolve_command(command: str) -> str:
    r"""把 "uvx" 解析成绝对路径。查找顺序：PATH → 本 venv 的 Scripts（pip install uv 会装在这）
    → %USERPROFILE%\.local\bin（uv 官方安装器默认位置，不一定在服务进程的 PATH 里）。"""
    found = shutil.which(command)
    if found:
        return found
    for candidate in (Path(sys.executable).parent / f"{command}.exe", Path.home() / ".local" / "bin" / f"{command}.exe"):
        if candidate.exists():
            return str(candidate)
    return command


def _prometheus_connection(settings) -> dict:
    from mcp.client.stdio import get_default_environment

    # MCP SDK 的 stdio 默认只透传一小部分环境变量（PATH / SYSTEMROOT / TEMP ...），这里在其基础上追加
    env = {**get_default_environment(), "PROMETHEUS_URL": settings.prometheus_url}
    return {
        "transport": "stdio",
        "command": _resolve_command(settings.prometheus_mcp_command),
        "args": settings.prometheus_mcp_args.split(),
        "env": env,
        "session_kwargs": {"read_timeout_seconds": timedelta(seconds=settings.mcp_read_timeout)},
    }


async def start_mcp() -> None:
    """FastAPI 启动时（后台任务）调用：建立持久会话并加载白名单工具。失败只记日志。"""
    global _mcp_stack, _mcp_tools
    settings = get_settings()
    if not settings.mcp_prometheus_enabled:
        _mcp_status["prometheus"] = "off"
        return
    _mcp_status["prometheus"] = "loading"
    # 延迟导入：没装适配器时（老环境）也不影响其它功能
    from langchain_mcp_adapters.client import MultiServerMCPClient
    from langchain_mcp_adapters.tools import load_mcp_tools

    stack = AsyncExitStack()
    try:
        client = MultiServerMCPClient({"prometheus": _prometheus_connection(settings)})
        session = await stack.enter_async_context(client.session("prometheus"))
        tools = await load_mcp_tools(
            session, server_name="prometheus", tool_name_prefix=True, handle_tool_errors=True,
        )
        wanted = {t.strip() for t in settings.prometheus_mcp_tools.split(",") if t.strip()}
        # 工具名 = 服务名前缀 + 原名（分隔下划线数量随适配器版本变化），取原名比对
        kept = [t for t in tools if re.sub(r"^prometheus_+", "", t.name) in wanted]
        if not kept:  # 白名单全写错时不至于一个工具都没有：退回全部
            kept = tools
        _mcp_stack = stack
        _mcp_tools = kept
        _mcp_status["prometheus"] = f"ok({len(kept)} tools)"
        logger.info("Prometheus MCP 就绪：%s", ", ".join(t.name for t in kept))
    except Exception as e:
        _mcp_status["prometheus"] = f"error: {type(e).__name__}: {str(e)[:120]}"
        logger.warning("Prometheus MCP 不可用，对话将没有监控查询工具：%s", e)
        try:
            await stack.aclose()
        except Exception:
            pass


async def stop_mcp() -> None:
    """FastAPI 关闭时调用：释放子进程。"""
    global _mcp_stack, _mcp_tools
    stack, _mcp_stack, _mcp_tools = _mcp_stack, None, []
    if stack is not None:
        try:
            await stack.aclose()
        except Exception:
            pass


def get_mcp_tools() -> list[BaseTool]:
    return list(_mcp_tools)


# ============================================================
# 2. MySQL 只读查询（原生工具）
# ============================================================
_SQL_ALLOWED = ("select", "show", "describe", "desc", "explain", "with")
# 关键字黑名单是第二道保险；第一道是账号只有 SELECT 权限，第三道是会话 READ ONLY
_SQL_FORBIDDEN = re.compile(
    r"\b(insert|update|delete|replace|drop|alter|create|truncate|grant|revoke|set|call|handler|"
    r"benchmark|sleep|load_file|get_lock|password)\b|into\s+(out|dump)file|for\s+update|lock\s+in\s+share\s+mode",
    re.IGNORECASE,
)
_SQL_HAS_LIMIT = re.compile(r"\blimit\s+\d+", re.IGNORECASE)
_SQL_COMMENTS = re.compile(r"(--[^\n]*|/\*.*?\*/|#[^\n]*)", re.DOTALL)
# user 表存 PBKDF2 口令哈希：SELECT * / u.* 不含 password 关键字也能把哈希整列带进对话上下文，
# 因此对 user 表要求显式列名（count(*) 除外）。表名匹配要容忍 schema 前缀与 JOIN 两种写法，
# 否则 `FROM ticket_agent.user`、`JOIN user u` 都能绕过去。
# 表引用三种写法都要覆盖：FROM user / JOIN user / 逗号连表 ", user"（后者曾绕过校验）
_SQL_USER_TABLE = re.compile(
    r"(?:\bfrom\b|\bjoin\b|,)\s*(?:`?\w+`?\s*\.\s*)?`?user`?\b", re.IGNORECASE)
_SQL_COUNT_STAR = re.compile(r"\bcount\s*\(\s*\*\s*\)", re.IGNORECASE)
_USER_SAFE_COLUMNS = "id / username / real_name / role / create_time"


def is_admin(role: str | None) -> bool:
    """角色判定：只有管理员才装配高权限工具（与后端 TicketUpdatePolicy.isAdmin 口径一致）。"""
    return (role or "").strip().lower() == "admin"


def _validate_readonly_sql(sql: str) -> tuple[str | None, str | None]:
    """返回 (清理后的 SQL, 错误信息)。规则：单条语句、首关键字在白名单、无黑名单关键字。"""
    cleaned = _SQL_COMMENTS.sub(" ", sql or "").strip().rstrip(";").strip()
    if not cleaned:
        return None, "SQL 为空"
    first = cleaned.split(None, 1)[0].lower()
    if first not in _SQL_ALLOWED:
        return None, f"只允许 SELECT / SHOW / DESCRIBE / EXPLAIN 查询，收到的是「{first.upper()}」"
    hit = _SQL_FORBIDDEN.search(cleaned)
    if hit:
        return None, f"只读工具不允许出现「{hit.group(0)}」"
    if _SQL_USER_TABLE.search(cleaned) and "*" in _SQL_COUNT_STAR.sub(" ", cleaned):
        return None, f"user 表只允许显式列名（{_USER_SAFE_COLUMNS}），禁止 * 通配（含口令哈希）"
    return cleaned, None


@tool
def sql_readonly_query(sql: str) -> str:
    """只读查询工单数据库（MySQL），用于统计 / 趋势 / 排名类问题。只允许 SELECT / SHOW / DESCRIBE / EXPLAIN，
    单次最多返回 200 行（没写 LIMIT 的 SELECT 自动补上）。不确定表结构时先执行 SHOW TABLES 或 DESCRIBE 表名。
    表结构（库 ticket_agent）：
    - ticket 工单：id, title, description, fault_type（hardware/network/software/account/other）, status
      （PENDING/PROCESSING/RESOLVED/CLOSED）, priority, submitter_id（提交人）, assignee_id（处理人）,
      resolution（处理结果）, ai_status, create_time, update_time
    - user 用户：id, username, real_name, role（admin/employee）, create_time（禁止 SELECT *）
    - knowledge 知识库：id, title, content, category, create_time
    - ticket_log 工单状态流转日志：id, ticket_id, from_status, to_status, operator_id, remark, create_time
    关联字段：ticket.submitter_id / assignee_id / ticket_log.operator_id → user.id；ticket_log.ticket_id → ticket.id。"""
    settings = get_settings()
    if not settings.mysql_ro_enabled:
        return json.dumps({"success": False, "message": "MySQL 只读查询未启用"}, ensure_ascii=False)
    cleaned, err = _validate_readonly_sql(sql)
    if err:
        return json.dumps({"success": False, "message": err}, ensure_ascii=False)
    max_rows = max(1, settings.mysql_ro_max_rows)
    # SELECT / WITH 没写 LIMIT 的自动补上；SHOW / DESCRIBE 本身结果有限
    if cleaned.split(None, 1)[0].lower() in ("select", "with") and not _SQL_HAS_LIMIT.search(cleaned):
        cleaned = f"{cleaned} LIMIT {max_rows}"
    try:
        conn = pymysql.connect(
            host=settings.mysql_ro_host, port=settings.mysql_ro_port,
            user=settings.mysql_ro_user, password=settings.mysql_ro_password,
            database=settings.mysql_ro_db, connect_timeout=3,
            read_timeout=settings.mysql_ro_query_timeout, write_timeout=5,
            charset="utf8mb4", cursorclass=pymysql.cursors.Cursor,
        )
    except Exception as e:
        logger.warning("MySQL 只读连接失败：%s", e)
        return json.dumps({"success": False, "message": f"数据库连接失败：{type(e).__name__}"}, ensure_ascii=False)
    try:
        with conn:
            with conn.cursor() as cur:
                cur.execute("SET SESSION TRANSACTION READ ONLY")
                cur.execute(cleaned)
                rows = cur.fetchmany(max_rows + 1)
                columns = [d[0] for d in (cur.description or [])]
        truncated = len(rows) > max_rows
        return json.dumps({
            "success": True, "columns": columns, "rows": rows[:max_rows],
            "row_count": min(len(rows), max_rows), "truncated": truncated,
        }, ensure_ascii=False, default=str)
    except Exception as e:
        return json.dumps({"success": False, "message": f"SQL 执行失败：{type(e).__name__}: {str(e)[:200]}"},
                          ensure_ascii=False)


# ============================================================
# 3. 联网搜索 / 读网页（DeepSeek Search & Fetch）
# ============================================================
_search_times: deque[float] = deque()
_fetch_times: deque[float] = deque()


def _budget_exceeded(times: deque[float], limit: int) -> bool:
    """滑动窗口预算判定：剔除一小时前的记录后，看是否已达上限。"""
    now = time.time()
    while times and now - times[0] > 3600:
        times.popleft()
    return len(times) >= limit


def _deepseek_headers(settings) -> dict:
    return {"Authorization": f"Bearer {settings.openai_api_key}", "Content-Type": "application/json"}


@tool
def web_search(query: str, count: int = 5) -> str:
    """联网搜索实时信息（DeepSeek Search）。当问题涉及知识库没有的报错代码、补丁、CVE、软件新版本、
    厂商公告时先调用它再回答。返回 JSON：{success, results:[{title, url, site_name, date, snippet, summary}]}。
    回答时必须注明来源链接；搜索结果是公开网络信息，不要当成公司内部数据。"""
    settings = get_settings()
    if not settings.web_search_enabled or not settings.openai_api_key:
        return json.dumps({"success": False, "message": "联网搜索未启用"}, ensure_ascii=False)
    query = (query or "").strip()[:128]
    if not query:
        return json.dumps({"success": False, "message": "搜索关键词为空"}, ensure_ascii=False)
    if _budget_exceeded(_search_times, settings.web_search_hourly_limit):
        return json.dumps({"success": False, "message": "联网搜索已达本小时上限，请稍后再试"}, ensure_ascii=False)
    count = max(1, min(int(count or settings.web_search_max_results), settings.web_search_max_results, 10))
    try:
        resp = requests.post(
            f"{settings.web_search_api_base.rstrip('/')}/v1/tools/search",
            headers=_deepseek_headers(settings),
            json={"query": query, "count": count, "need_content": False},
            timeout=15,
        )
        resp.raise_for_status()
        _search_times.append(time.time())
        items = []
        for r in resp.json().get("results", [])[:count]:
            items.append({
                "title": r.get("title"), "url": r.get("url"), "site_name": r.get("site_name"),
                "date": r.get("date"), "snippet": r.get("snippet"), "summary": (r.get("summary") or "")[:600],
            })
        return json.dumps({"success": True, "query": query, "results": items}, ensure_ascii=False)
    except requests.HTTPError as e:
        return json.dumps({"success": False, "message": f"搜索接口返回 {e.response.status_code}"}, ensure_ascii=False)
    except Exception as e:
        logger.warning("联网搜索失败：%s", e)
        return json.dumps({"success": False, "message": f"搜索失败：{type(e).__name__}"}, ensure_ascii=False)


@tool
def web_fetch(url: str) -> str:
    """读取一个网页的正文（Markdown），配合 web_search 使用：先搜索拿到链接，再用它读全文。
    正文最多返回前 6000 字。只能读 http/https 页面。"""
    settings = get_settings()
    if not settings.web_search_enabled or not settings.openai_api_key:
        return json.dumps({"success": False, "message": "网页读取未启用"}, ensure_ascii=False)
    url = (url or "").strip()
    if not url.lower().startswith(("http://", "https://")):
        return json.dumps({"success": False, "message": "只支持 http/https 链接"}, ensure_ascii=False)
    # 与 web_search 一样受每小时预算约束：此前 web_fetch 完全没有限额，
    # 模型陷入「搜索→读取→再搜索」循环时会把按次计费的接口刷爆。
    if _budget_exceeded(_fetch_times, settings.web_fetch_hourly_limit):
        return json.dumps({"success": False, "message": "网页读取已达本小时上限，请稍后再试"}, ensure_ascii=False)
    try:
        resp = requests.post(
            f"{settings.web_search_api_base.rstrip('/')}/v1/tools/fetch",
            headers=_deepseek_headers(settings), json={"url": url[:8192]}, timeout=20,
        )
        resp.raise_for_status()
        _fetch_times.append(time.time())
        page = resp.json()
        content = (page.get("content") or "")[: settings.web_fetch_max_chars]
        if not content:
            return json.dumps({"success": False, "message": "页面没有可读正文（可能被站点策略拦截）"}, ensure_ascii=False)
        return json.dumps({"success": True, "title": page.get("title") or "", "url": url, "content": content},
                          ensure_ascii=False)
    except requests.HTTPError as e:
        return json.dumps({"success": False, "message": f"读取网页返回 {e.response.status_code}"}, ensure_ascii=False)
    except Exception as e:
        logger.warning("读取网页失败：%s", e)
        return json.dumps({"success": False, "message": f"读取网页失败：{type(e).__name__}"}, ensure_ascii=False)


# ============================================================
# 对外：工具列表 / 状态
# ============================================================
def static_tools(role: str | None = "") -> list[BaseTool]:
    """按 .env 开关 + 当前用户角色返回原生工具（MySQL 只读 / 联网搜索 / 读网页）。

    MySQL 只读工具直连数据库，绕过后端的数据范围（app.auth.data-scope=own）与字段级权限：
    员工一旦拿到它就能查到别人的工单、甚至 user 表。因此只对管理员装配，
    员工侧只能走受权限约束的工单接口（list_tickets / get_ticket 携带本人令牌回调后端）。
    """
    settings = get_settings()
    tools: list[BaseTool] = []
    if settings.mysql_ro_enabled and settings.mysql_ro_password and is_admin(role):
        tools.append(sql_readonly_query)
    if settings.web_search_enabled and settings.openai_api_key:
        tools.extend([web_search, web_fetch])
    return tools


def status() -> dict:
    """/health 用：各外部工具的可用状态（不暴露地址和密钥）。"""
    settings = get_settings()
    mysql_on = bool(settings.mysql_ro_enabled and settings.mysql_ro_password)
    return {
        "prometheusMcp": _mcp_status.get("prometheus", "off"),
        # 配置级开关：表示「启用了」，不代表每个用户都拿得到
        "mysqlReadonly": "on" if mysql_on else "off",
        # 实际装配范围：只读 SQL 能绕过数据范围，只有管理员会话才会注入该工具
        "mysqlReadonlyScope": "admin" if mysql_on else "off",
        "webSearch": "on" if (settings.web_search_enabled and settings.openai_api_key) else "off",
    }
