"""
接口入参 / 出参模型（pydantic BaseModel）。

字段命名与 SpringBoot AgentClient 发送的 JSON 完全对齐（驼峰）：
- /agent/analyze  : {ticketId, title, description}      -> {faultType, suggestion, similar}
- /agent/chat     : {message, ticketId}                 -> {reply, faultType, toolCalls}
- /agent/vectorize: {knowledgeId, title, content}       -> {vectorId}

⚠ AnalyzeResponse.similar 是【JSON 字符串】而非数组：
后端 RestTemplate 拿到后直接 toString() 落库，前端 JSON.parse 还原；
返回数组会被 Java 转成 {key=value} 文本，前端解析必失败。
"""
from typing import Any, Optional

from pydantic import BaseModel, Field


# ---------- 工单分析 ----------
class AnalyzeRequest(BaseModel):
    """工单分析入参（SpringBoot 提交工单后同步调用）。"""
    ticketId: Optional[int] = Field(None, description="后端落库后的工单 ID")
    title: str = Field(..., description="工单标题")
    description: str = Field(..., description="故障描述")
    # 后端 AgentClient 发的是驼峰 faultType；不加 alias 会被 pydantic 静默丢弃，
    # 同步链路因此永远拿不到用户自选的故障类型
    fault_type: Optional[str] = Field(None, alias="faultType", description="用户自选故障类型（可选，仅兜底用）")


class AnalyzeResponse(BaseModel):
    """工单分析出参。"""
    faultType: str = Field(..., description="故障类型 network/hardware/software/account/other")
    suggestion: str = Field(..., description="AI 处理建议")
    similar: str = Field("[]", description="相似工单/知识，JSON 字符串（前端 JSON.parse）")


# ---------- AI 对话 ----------
class ChatRequest(BaseModel):
    """对话入参。后端转发 message、可选 ticketId、可选 sessionId、当前用户令牌、ID 与角色。"""
    # 限长与后端 ChatRequest 的 @Size(max=4000) 对齐：超长消息会直接顶满模型上下文，token 与延迟都失控
    message: str = Field(..., max_length=4000, description="用户消息")
    ticketId: Optional[int] = Field(None, description="页面关联工单 ID（可选上下文）")
    sessionId: Optional[str] = Field(
        None, max_length=128, description="前端会话标识：对话记忆按它存在 Agent 独占 Redis 中")
    # 只接收令牌：用户 ID 与角色由 Agent 用该令牌回查后端 /user/me 得到，
    # 请求体里即便带 userId / userRole 也不会被采信（pydantic 默认忽略多余字段）。
    userToken: str = Field("", description="当前用户的 JWT 原文：既用于工具回调，也用于确认身份与角色")


class ChatResponse(BaseModel):
    """对话出参。toolCalls 为工具调用链，当前后端 DTO 只取 reply/faultType，
    字段保留以便后端后续扩展透传，前端已兼容。"""
    reply: str = Field(..., description="AI 回复文本")
    faultType: Optional[str] = Field(None, description="识别出的故障类型（如有）")
    toolCalls: list[dict[str, Any]] = Field(default_factory=list, description="工具调用链")


class ChatHistoryItem(BaseModel):
    """一条历史消息：只含角色与正文，不含工具报文。"""
    role: str = Field(..., description="user / assistant")
    content: str = Field(..., description="消息正文")


class ChatHistoryResponse(BaseModel):
    """会话历史：前端刷新页面后据此恢复对话。"""
    sessionId: str = Field(..., description="会话标识")
    messages: list[ChatHistoryItem] = Field(default_factory=list, description="按时间顺序的历史消息")
    maxRounds: int = Field(10, description="服务端最多保留的轮数")


class ChatSessionItem(BaseModel):
    """会话列表里的一项：标题取该会话第一句用户消息，updatedAt 为最近一轮对话的时间。"""
    sessionId: str = Field(..., description="会话标识")
    title: str = Field("新会话", description="会话标题（首句前 30 字）")
    updatedAt: int = Field(0, description="最近一次对话的 Unix 秒")
    messageCount: int = Field(0, description="当前保留的消息条数（1 轮 = 2 条）")


class ChatSessionsResponse(BaseModel):
    """某用户的会话列表（最近使用在前）。"""
    userId: int = Field(..., description="用户 ID")
    sessions: list[ChatSessionItem] = Field(default_factory=list, description="会话列表")
    maxSessions: int = Field(5, description="每个用户最多保留的会话数")


# ---------- 知识向量化 ----------
class VectorizeRequest(BaseModel):
    """知识向量化入参（新增/编辑知识后后端调用）。"""
    knowledgeId: int = Field(..., description="知识 ID（作为 Milvus 主键）")
    title: str = Field(..., description="知识标题")
    content: str = Field(..., description="知识内容")


class VectorizeResponse(BaseModel):
    """向量化出参。失败时 vectorId=None，后端跳过回填，不影响知识落库。"""
    vectorId: Optional[str] = Field(None, description="Milvus 向量 ID")


# ---------- 知识向量删除 ----------
class KnowledgeDeleteRequest(BaseModel):
    """知识删除入参（后端删除知识后同步调用，清理 Milvus 向量）。"""
    knowledgeId: int = Field(..., description="要删除向量的知识 ID")


class KnowledgeDeleteResponse(BaseModel):
    """向量删除出参。Milvus 缺席时 success=False，后端容错忽略。"""
    success: bool = Field(..., description="向量删除是否成功")


# ---------- 工单标量同步 ----------
class TicketSyncRequest(BaseModel):
    """工单状态 / 故障类型变更后由后端调用：重新编码并 upsert，刷新 Milvus 中的标量字段。"""
    ticketId: int = Field(..., description="工单 ID")
    title: str = Field(..., description="工单标题")
    description: str = Field("", description="故障描述")
    status: str = Field("PENDING", description="当前状态")
    faultType: str = Field("", description="当前故障类型")


class TicketSyncResponse(BaseModel):
    """同步结果。Milvus 缺席时 success=False，后端只记日志。"""
    success: bool = Field(..., description="是否同步成功")