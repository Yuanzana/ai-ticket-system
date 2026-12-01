"""
对话侧工具 —— Agent 反向调用 SpringBoot 后端（tools_chat.py）。

认证机制（关键，别改错）：
- 对话工具以「当前用户」的令牌回调后端：后端转发 /agent/chat 时把用户 JWT 原文
  放在 userToken 字段，这里原样放进 Authorization 头。后端的数据范围与字段级权限
  （TicketUpdatePolicy）对 AI 与对页面一视同仁——员工借 AI 之手也查不到 / 改不了无权的工单。
- Agent 不再持有用户体系的签名密钥，也不再冒充 admin。

写操作安全：
- update_ticket 不直接执行，只返回 needs_confirm=true + 待执行动作（action），
  由前端弹出确认、用户点击后用本人令牌调后端 PUT /ticket/{id}。
  这样即使 LLM 被 prompt injection 诱导，也无法单方面修改任何工单。
- 工具结果里带 needs_confirm / action 字段，chat_agent 会透传给前端。

所有工具返回 JSON 字符串并带 success 标记：LLM 能看到失败原因并调整策略，前端工具链也能直接展示。
"""
import json

import requests
from langchain_core.tools import tool

from app.config import get_settings
from app.logging_setup import get_trace_id
from app.tools import search_similar_knowledge

# 工单状态枚举：与后端 / 前端一致
VALID_STATUS = {"PENDING", "PROCESSING", "RESOLVED", "CLOSED"}
VALID_FAULT_TYPES = {"network", "hardware", "software", "account", "other"}

# 模块级 Session：复用 TCP 连接，避免每次工具调用重新握手
_session = requests.Session()


def _headers(user_token: str) -> dict:
    """回调请求头：用户令牌 + 内部 traceId + UTF-8 JSON。"""
    return {
        "Authorization": f"Bearer {user_token}",
        "Content-Type": "application/json;charset=UTF-8",
        "X-Trace-Id": get_trace_id(),
    }


def _call(user_token: str, method: str, path: str, params: dict | None = None,
          body: dict | None = None):
    """统一请求后端并解包 Result{code,msg,data}；业务码非 200 抛异常。"""
    s = get_settings()
    resp = _session.request(
        method, s.backend_base_url + path,
        headers=_headers(user_token), params=params, json=body,
        timeout=s.backend_timeout,
    )
    resp.raise_for_status()
    data = resp.json()
    if data.get("code") != 200:
        raise RuntimeError(data.get("msg") or f"后端业务码 {data.get('code')}")
    return data.get("data")


def _ok(data) -> str:
    return json.dumps({"success": True, "data": data}, ensure_ascii=False, default=str)


def _err(e: Exception) -> str:
    return json.dumps({"success": False, "error": str(e)}, ensure_ascii=False)


def fetch_identity(user_token: str) -> dict | None:
    """用用户令牌向后端确认「我是谁、什么角色」。

    为什么不采信请求体里的 userId / userRole：那等于让调用方自己声明权限，
    只要绕过后端直接打 :8000/agent/chat 就能自称 admin。这里以已验签的令牌为准，
    由后端 /user/me 返回权威身份；调用失败一律按「无身份」处理（最小权限）。
    """
    if not user_token:
        return None
    try:
        data = _call(user_token, "GET", "/user/me")
    except Exception as e:  # 令牌过期 / 后端不可用 / 业务码非 200
        logger = __import__("logging").getLogger(__name__)
        logger.warning("身份校验失败，按无身份处理：%s", e)
        return None
    return data if isinstance(data, dict) else None


def build_tools(user_token: str) -> list:
    """按请求构建工具列表：工具闭包持有该用户的令牌，每个请求一份，互不串用。"""

    @tool
    def get_ticket(ticket_id: int) -> str:
        """查询指定工单的详情（标题、描述、状态、故障类型、AI 建议等）。参数 ticket_id 为工单 ID。"""
        try:
            return _ok(_call(user_token, "GET", f"/ticket/{int(ticket_id)}"))
        except Exception as e:
            return _err(e)

    @tool
    def list_tickets(status: str = "", page: int = 1, size: int = 5) -> str:
        """分页查询工单列表。status 可选过滤：PENDING(待处理)/PROCESSING(处理中)/RESOLVED(已解决)/CLOSED(已关闭)，留空查全部。"""
        try:
            params = {"page": page, "size": size}
            if status:
                params["status"] = status
            data = _call(user_token, "GET", "/ticket/list", params=params)
            # 只回传列表页需要的字段，控制 token
            records = [{
                "id": r.get("id"), "title": r.get("title"), "status": r.get("status"),
                "faultType": r.get("faultType"), "priority": r.get("priority"),
                "createTime": r.get("createTime"),
            } for r in (data or {}).get("records", [])]
            return _ok({"total": (data or {}).get("total", 0), "records": records})
        except Exception as e:
            return _err(e)

    @tool
    def update_ticket(ticket_id: int, status: str = "", fault_type: str = "", resolution: str = "") -> str:
        """提交一次工单修改申请（不会直接生效）：status 取 PENDING/PROCESSING/RESOLVED/CLOSED；
        fault_type 取 network/hardware/software/account/other；resolution 为处理结果说明。至少传一项。
        调用后会返回 needs_confirm=true，必须告诉用户「已在页面生成待确认操作，请点击确认后才会执行」。"""
        body = {}
        if status:
            if status.upper() not in VALID_STATUS:
                return _err(ValueError(f"非法状态 {status}，可选 {sorted(VALID_STATUS)}"))
            body["status"] = status.upper()
        if fault_type:
            if fault_type.lower() not in VALID_FAULT_TYPES:
                return _err(ValueError(f"非法故障类型 {fault_type}，可选 {sorted(VALID_FAULT_TYPES)}"))
            body["faultType"] = fault_type.lower()
        if resolution:
            body["resolution"] = resolution
        if not body:
            return _err(ValueError("status / fault_type / resolution 至少传一项"))
        changes = "、".join(
            f"{k}={v}" for k, v in body.items())
        return json.dumps({
            "success": True,
            "needs_confirm": True,
            "message": "写操作需要用户在页面确认后才会执行",
            "action": {
                "method": "PUT",
                "path": f"/ticket/{int(ticket_id)}",
                "ticket_id": int(ticket_id),
                "body": body,
                "summary": f"将工单 #{int(ticket_id)} 的 {changes}",
            },
        }, ensure_ascii=False)

    @tool
    def search_knowledge_base(query: str) -> str:
        """语义检索运维知识库，返回最相关的知识条目（标题、内容、相似度）。query 为问题或故障描述。"""
        # 直接复用分析侧的向量检索工具函数，避免两套实现
        return search_similar_knowledge.func(query)

    return [get_ticket, list_tickets, update_ticket, search_knowledge_base]
