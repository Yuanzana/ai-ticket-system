"""
对话 Agent —— 基于 langchain 1.3 的 create_agent（官方预置 ReAct 工具循环）。

- create_agent 由 langchain 1.3.18 提供（requirements 里特意钉住版本：
  langchain < 1.3 会把 langgraph 钉在旧版，缺 ExecutionInfo 符号跑不起来）
- 每个请求用当前用户的令牌构建一份工具列表并编译 agent（编译开销毫秒级，
  相对于 LLM 数秒的耗时可忽略），工具回调权限与用户本人完全一致
- 限制推理步数（chat_max_steps，默认 6）：防止模型陷入工具循环、无限消耗后端与 LLM
- 返回 {reply, faultType, toolCalls}：toolCalls 记录工具调用链
  （tool/args/result/success/needs_confirm/action），与前端 ChatWindow 的展示字段对齐
- 异常对外只返回通用文案，细节进日志（不把内部地址、密钥片段透给调用方）
"""
import asyncio
import logging
from typing import Any

from langchain.agents import create_agent
from langchain_core.messages import AIMessage, HumanMessage, ToolMessage
from pydantic import BaseModel, PrivateAttr

from app import chat_memory, extra_tools
from app.config import get_settings
from app.json_utils import parse_llm_json
from app.llm import get_llm
from app.tools_chat import build_tools

logger = logging.getLogger(__name__)

_SYSTEM_PROMPT = """你是「IT 运维工单智能助手」，服务对象是公司员工与运维管理员。

你拥有以下工具：
- get_ticket：查工单详情
- list_tickets：按状态分页查工单列表
- update_ticket：提交工单修改申请（状态 / 故障类型 / 处理结果）。注意：它不会直接生效，
  会返回 needs_confirm=true，页面会展示「确认执行」按钮，用户点击后才真正修改。
- search_knowledge_base：语义检索运维知识库
{extra_tools}
行为准则：
1. 涉及工单数据的问题，必须先调工具拿真实数据再回答，严禁编造工单号、状态或统计数字。
2. 故障咨询优先检索知识库，结合命中条目给出分步骤建议；知识库没有命中就凭运维经验回答并注明。
3. 用户要求修改工单时，先查工单是否存在，再调用 update_ticket 生成待确认操作，
   然后明确告诉用户：操作尚未执行，请在页面点击「确认执行」。不要声称已经修改成功。
4. 工具返回 success=false 时，把失败原因如实告知用户，不要假装成功。
5. 回答用简体中文，简洁、分点，不要输出 JSON 或工具原始报文。"""

_PROMPT_SECTIONS = {
    "prometheus": """- prometheus__execute_query / prometheus__execute_range_query：执行 PromQL 查询监控系统真实指标
- prometheus__list_metrics / prometheus__get_metric_metadata：先找指标名和含义，再写 PromQL
- prometheus__get_targets：看哪些抓取目标 up / down
  用法：用户问「服务是否正常 / 是不是变慢了 / 某组件挂了吗」时，先查指标再下结论；指标名不确定时先 list_metrics。
  本系统指标示例：http_server_requests_seconds_*（后端接口耗时）、up、redis_*、jvm_*。""",
    "mysql": """- sql_readonly_query：只读查询工单数据库（SELECT / SHOW / DESCRIBE），最多 200 行
  用法：数量 / 趋势 / 排名 / 占比类问题（如「本月哪类故障最多」）用它；不确定字段先 DESCRIBE。""",
    "web": """- web_search：联网搜索实时信息；web_fetch：读取网页正文
  用法：知识库没有的报错代码、补丁、CVE、软件新版本先搜再答，并附来源链接；搜索结果是公开信息，不是公司内部数据。""",
}


def _build_system_prompt(tools: list) -> str:
    """按实际装配的工具拼接提示词，没启用的能力不写进去，避免模型去调不存在的工具。"""
    names = {getattr(t, "name", "") for t in tools}
    sections = []
    if any(n.startswith("prometheus__") for n in names):
        sections.append(_PROMPT_SECTIONS["prometheus"])
    if "sql_readonly_query" in names:
        sections.append(_PROMPT_SECTIONS["mysql"])
    if "web_search" in names:
        sections.append(_PROMPT_SECTIONS["web"])
    return _SYSTEM_PROMPT.format(extra_tools="\n".join(sections))


def _extract_reply(messages: list) -> str:
    """取最后一条 AI 消息的文本作为回复（兼容 content 为分块列表的情况）。"""
    for msg in reversed(messages):
        if isinstance(msg, AIMessage) and msg.content:
            if isinstance(msg.content, str):
                return msg.content
            if isinstance(msg.content, list):
                parts = [p.get("text", "") if isinstance(p, dict) else str(p)
                         for p in msg.content]
                text = "".join(parts).strip()
                if text:
                    return text
    return "（AI 未产生回复）"


def _extract_tool_calls(messages: list) -> list[dict]:
    """从消息流还原工具调用链：AIMessage.tool_calls 与 ToolMessage 按 id 配对。

    工具结果是 JSON 字符串；若其中含 needs_confirm / action（写操作申请），一并透传给前端。
    """
    tool_msgs = {m.tool_call_id: m for m in messages if isinstance(m, ToolMessage)}
    calls = []
    for msg in messages:
        if not isinstance(msg, AIMessage):
            continue
        for tc in (msg.tool_calls or []):
            tm = tool_msgs.get(tc.get("id"))
            result = _tool_text(tm.content) if tm is not None else ""
            call: dict[str, Any] = {
                "tool": tc.get("name", ""),
                "args": tc.get("args", {}),
                # 结果截断，防止前端工具链面板被超长报文撑爆
                "result": result[:800],
                "success": getattr(tm, "status", "success") != "error" if tm is not None else False,
            }
            parsed = parse_llm_json(result)
            if isinstance(parsed, dict):
                if parsed.get("needs_confirm"):
                    call["needs_confirm"] = True
                    call["action"] = parsed.get("action")
                    call["message"] = parsed.get("message")
                if parsed.get("success") is False:
                    call["success"] = False
            calls.append(call)
    return calls


def _tool_text(content) -> str:
    """ToolMessage.content 可能是 str，也可能是内容块列表（MCP 工具）——统一拍平成文本。"""
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        parts = []
        for p in content:
            if isinstance(p, dict):
                parts.append(str(p.get("text", "")))
            else:
                parts.append(str(p))
        return "\n".join(parts)
    return str(content)


class ChatAgent(BaseModel):
    """对话 Agent 封装：按请求编译 agent 并执行一次。

    工具 = 与用户身份绑定的工单工具（build_tools，每个请求重建）
         + 进程级外部工具（extra_tools：Prometheus MCP / MySQL 只读 / 联网搜索，启动时装配）。

    多轮记忆：先从 Agent 独占 Redis 读取该 sessionId 的历史（chat_memory），
    拼成 [历史..., 当前这句] 再交给模型；执行成功后把本轮 user / assistant 两条追加回去。
    历史只含正文，不含工具报文；Redis 不可用时退化为无记忆。

    ⚠ 必须用 await arun()：Prometheus MCP 的会话绑定在服务启动时的事件循环上，
    同步 invoke 会在别的线程 / 事件循环里调用它而失败。run() 只给没有 MCP 工具的场景（脚本 / 测试）兜底。
    """

    def _assemble_tools(self, user_token: str, user_role: str = "") -> list:
        """工具 = 按角色装配的外部工具 + 与用户令牌绑定的工单工具。

        user_role 参与装配：MySQL 只读工具能绕过后端数据范围，只发给管理员。
        """
        return (build_tools(user_token)
                + extra_tools.static_tools(user_role)
                + extra_tools.get_mcp_tools())

    async def arun(self, message: str, ticket_id: int | None = None, user_token: str = "",
                   session_id: str | None = None, user_id: int | None = None,
                   user_role: str = "") -> dict:
        """执行一轮对话（异步）。ticket_id 为前端页面关联的工单（可选上下文）；
        user_token 为当前用户的 JWT 原文（后端转发），工具回调用它调用后端；
        session_id 为会话标识，记忆按它存取；user_id 用于把会话登记到该用户的会话列表；
        user_role 为当前用户角色（后端从令牌解析），决定是否装配只读 SQL 等高权限工具。"""
        try:
            tools = self._assemble_tools(user_token, user_role)
            agent = create_agent(
                model=get_llm(),
                tools=tools,
                system_prompt=_build_system_prompt(tools),
            )
            text = message
            if ticket_id:
                text = f"{message}\n（当前页面关联工单 ID：{ticket_id}，可优先围绕它查询或操作）"

            history = chat_memory.load_history(session_id) if session_id else []
            messages: list = []
            for item in history:
                if item["role"] == "user":
                    messages.append(HumanMessage(content=item["content"]))
                else:
                    messages.append(AIMessage(content=item["content"]))
            messages.append(HumanMessage(content=text))

            result = await agent.ainvoke(
                {"messages": messages},
                config={"recursion_limit": max(2, get_settings().chat_max_steps * 2)},
            )
            reply = _extract_reply(result.get("messages", []))
            if session_id:
                chat_memory.append_turn(session_id, message, reply, user_id)
            return {
                "reply": reply,
                "faultType": None,  # 对话场景不强制产出故障类型，后端字段允许为空
                "toolCalls": _extract_tool_calls(result.get("messages", [])),
            }
        except Exception as e:
            # LLM / 网络异常：记录完整堆栈，对外只给通用文案
            logger.exception("对话 Agent 执行异常")
            return {
                "reply": "AI 助手处理失败，请稍后重试；若持续失败请联系管理员检查 LLM 配置。",
                "faultType": None,
                "toolCalls": [],
            }

    def run(self, message: str, ticket_id: int | None = None, user_token: str = "",
            session_id: str | None = None, user_id: int | None = None,
            user_role: str = "") -> dict:
        """同步包装：仅在当前线程没有事件循环、且未装配 MCP 工具时可用（脚本 / 单测）。"""
        if extra_tools.get_mcp_tools():
            raise RuntimeError("已装配 MCP 工具，必须通过 await ChatAgent.arun() 在服务事件循环中执行")
        try:
            asyncio.get_running_loop()
        except RuntimeError:
            return asyncio.run(self.arun(message, ticket_id, user_token, session_id, user_id, user_role))
        raise RuntimeError("当前已在事件循环中，请直接 await ChatAgent.arun()")
