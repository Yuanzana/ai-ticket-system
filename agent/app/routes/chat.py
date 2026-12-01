"""AI 对话路由：POST /agent/chat、GET|DELETE /agent/chat/history、GET /agent/chat/sessions。"""
import logging

from fastapi import APIRouter, HTTPException, Query

from app import chat_memory
from app.chat_agent import ChatAgent
from app.tools_chat import fetch_identity
from app.config import get_settings
from app.schemas import (
    ChatHistoryItem,
    ChatHistoryResponse,
    ChatRequest,
    ChatResponse,
    ChatSessionItem,
    ChatSessionsResponse,
)

logger = logging.getLogger(__name__)
router = APIRouter()


@router.post("/chat", response_model=ChatResponse)
async def chat(req: ChatRequest):
    """接收后端转发的用户消息，走 create_agent 工具循环（查工单/申请改状态/检索知识库/查监控/只读 SQL/联网搜索）。

    必须是 async：Prometheus MCP 的会话绑定在服务事件循环上，ainvoke 才能在同一 loop 里调用它。
    必须携带 userToken（当前用户的 JWT 原文）：工具回调用它调用后端，权限随用户本人。
    带 sessionId 时启用多轮记忆（Agent 独占 Redis）；带 userId 时把会话登记到该用户的会话列表。
    ChatAgent.arun 内部已兜底 LLM 异常并返回降级提示文本；这里仅兜底未预期异常，
    且不把异常原文透给调用方。
    """
    if not req.userToken:
        raise HTTPException(status_code=401, detail="缺少用户令牌（userToken）")
    # 身份（ID / 角色）一律由令牌向后端确认，绝不采信请求体自报——
    # 否则绕过后端直接打 /agent/chat 就能自称 admin，进而拿到只读 SQL 这类高权限工具
    identity = fetch_identity(req.userToken)
    # 后端 /user/me 返回的是 LoginResponse：{userId, username, realName, role}
    user_id = identity.get("userId") if identity else None
    if user_id is None:
        raise HTTPException(status_code=401, detail="用户令牌无效或已过期")
    user_role = str(identity.get("role") or "")
    # 归属校验：已有记忆却不属于本人的 sessionId 直接拒绝，防止往别人会话里写 / 读别人上下文
    if req.sessionId and chat_memory.exists(req.sessionId) \
            and not chat_memory.owns_session(user_id, req.sessionId):
        raise HTTPException(status_code=400, detail="会话不存在或不属于当前用户，请新建会话")
    try:
        result = await ChatAgent().arun(req.message, req.ticketId, req.userToken,
                                        req.sessionId, user_id, user_role)
        return ChatResponse(**result)
    except Exception:
        logger.exception("对话异常")
        raise HTTPException(status_code=500, detail="对话失败，请稍后重试")


@router.get("/chat/sessions", response_model=ChatSessionsResponse)
def chat_sessions(userId: int = Query(..., gt=0, description="用户 ID（后端从令牌解析）")):
    """返回该用户的会话列表（最近使用在前，最多 chat_max_sessions 个）。Redis 不可用返回空列表。"""
    sessions = [ChatSessionItem(**s) for s in chat_memory.list_sessions(userId)]
    return ChatSessionsResponse(userId=userId, sessions=sessions, maxSessions=get_settings().chat_max_sessions)


@router.get("/chat/history", response_model=ChatHistoryResponse)
def chat_history(
    sessionId: str = Query(..., min_length=1, max_length=128),
    userId: int | None = Query(None, gt=0, description="传了则校验会话归属：不是本人的会话返回空"),
):
    """返回会话历史（前端刷新 / 切换会话时恢复对话）。无记忆 / 不属于该用户 / Redis 不可用时返回空列表。"""
    return ChatHistoryResponse(
        sessionId=sessionId,
        messages=[ChatHistoryItem(**m) for m in chat_memory.load_history(sessionId, userId)],
        maxRounds=get_settings().chat_history_rounds,
    )


@router.delete("/chat/history")
def clear_chat_history(
    sessionId: str = Query(..., min_length=1, max_length=128),
    userId: int | None = Query(None, gt=0, description="传了则同时从该用户的会话列表移除"),
):
    """删除会话（记忆 + 元信息 + 列表项）。返回 {"success": true|false}（false = 本来就不存在）。"""
    ok = chat_memory.clear(sessionId, userId)
    return {"success": ok}
