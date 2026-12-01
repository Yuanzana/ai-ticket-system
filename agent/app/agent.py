"""
工单分析 Agent —— 同步流水线（提交工单时由 SpringBoot 同步调用）。

流程：
1. RAG 召回：查询文本只编码一次，同一向量同时用于相似工单与知识库检索
2. 命中 Redis 分析缓存时跳过检索与 LLM，只补一次工单向量入库
3. LLM 分析：把工单与召回结果一起喂给大模型，产出故障类型 + 处理建议（严格 JSON）
4. 降级兜底：LLM 不可用时走关键词规则分类 + 模板建议，保证提交工单永远有分析结果
5. 工单自身向量化入库（复用第 1 步的向量），供后续工单检索
6. 组装返回：{faultType, suggestion, similar}
   ⚠ similar 必须是 JSON 字符串：后端拿到后直接 toString() 落库，
     前端再 JSON.parse；若返回数组会被 Java 转成 {key=value} 格式导致前端解析失败
"""
import json
import logging
import re

from langchain_core.messages import HumanMessage, SystemMessage

from app import cache, vector_store
from app.config import get_settings
from app.json_utils import parse_llm_json
from app.llm import embed_text, get_llm

logger = logging.getLogger(__name__)

# 故障类型枚举：与前端 categoryLabel / 提交表单的选项保持一致
FAULT_TYPES = {"network", "hardware", "software", "account", "other"}
FAULT_LABELS = {"network": "网络", "hardware": "硬件", "software": "软件",
                "account": "账号", "other": "其他"}

# 关键词规则分类：LLM 挂掉时的兜底，也用于校验 LLM 输出
_RULES = [
    ("network", ["网络", "断网", "断线", "wifi", "网卡", "ping", "超时", "连接不上", "掉线", "vpn", "dns", "ip"]),
    ("account", ["账号", "账户", "密码", "登录", "登陆", "权限", "锁定", "解锁", "认证", "token"]),
    ("hardware", ["硬件", "蓝屏", "内存", "硬盘", "磁盘", "开机", "风扇", "温度", "死机", "打印机", "显示器", "键盘", "鼠标", "电源"]),
    ("software", ["软件", "安装", "崩溃", "闪退", "报错", "更新", "版本", "系统", "驱动", "office", "浏览器", "卡死"]),
]

_SYSTEM_PROMPT = """你是资深 IT 运维工程师，负责分析用户提交的故障工单。
请完成两件事：
1. 判定故障类型 fault_type，只能取：network(网络) / hardware(硬件) / software(软件) / account(账号) / other(其他)
2. 给出处理建议 suggestion：100~200 字，分步骤、具体可操作；若提供了相似工单或知识库参考，优先结合其中的解决办法。

只输出一个 JSON 对象，不要输出任何其他文字，格式：
{"fault_type": "...", "suggestion": "..."}"""


def _rule_classify(text: str) -> str:
    """关键词规则分类：命中哪类关键词就归哪类，全不中归 other。"""
    low = text.lower()
    for fault_type, keywords in _RULES:
        if any(k in low for k in keywords):
            return fault_type
    return "other"


def _rule_suggestion(fault_type: str) -> str:
    """LLM 不可用时的模板建议，保证工单提交链路不空手而归。"""
    tips = {
        "network": "建议先检查本机网络：1) ping 网关与外网确认连通性；2) 检查网卡 / WiFi 是否禁用；3) 重启路由器或切换网络；4) 仍异常则联系网络管理员排查交换机端口。",
        "hardware": "建议先做硬件自检：1) 记录蓝屏代码或异常现象；2) 检查内存 / 硬盘连接与温度；3) 运行系统自带硬件诊断；4) 确认损坏后走备件更换流程。",
        "software": "建议按软件故障排查：1) 记录完整报错信息；2) 重启应用 / 系统复现问题；3) 检查版本与补丁，必要时重装；4) 仍无法解决则升级给应用负责人。",
        "account": "建议按账号问题处理：1) 确认账号是否被锁定或过期；2) 走自助密码重置流程；3) 核对权限 / 角色配置；4) 涉及敏感权限变更需管理员审批。",
        "other": "建议先补充复现步骤与报错截图，按「先软后硬、先本机后网络」的顺序排查；若 30 分钟内无法定位，请升级给对应运维小组。",
    }
    return tips.get(fault_type, tips["other"])


def _llm_analyze(title: str, description: str,
                 tickets: list[dict], knowledge: list[dict]) -> tuple[str, str] | None:
    """调 LLM 做分类 + 建议；任何异常返回 None 交给规则兜底。"""
    try:
        # 召回结果拼进提示词（RAG）：只取标题 + 内容摘要，控制 token
        refs = []
        for t in tickets[:3]:
            refs.append(f"[相似工单#{t.get('id')} | {t.get('fault_type') or '未分类'} | 相似度{t.get('score')}] "
                        f"{t.get('title')}：{str(t.get('content', ''))[:200]}")
        for k in knowledge[:2]:
            refs.append(f"[知识库#{k.get('id')} | 相似度{k.get('score')}] "
                        f"{k.get('title')}：{str(k.get('content', ''))[:300]}")
        ref_text = "\n".join(refs) if refs else "（暂无相似工单与知识库参考）"
        user_prompt = (f"工单标题：{title}\n故障描述：{description}\n\n"
                       f"历史参考：\n{ref_text}\n\n请输出 JSON。")

        # DeepSeek 等 OpenAI 兼容服务支持 json_object 响应格式，强制纯 JSON 输出
        llm = get_llm().bind(response_format={"type": "json_object"})
        resp = llm.invoke([SystemMessage(content=_SYSTEM_PROMPT),
                           HumanMessage(content=user_prompt)])
        text = resp.content if isinstance(resp.content, str) else str(resp.content)
        # 容错解析：LLM 可能包 ```json 围栏或附加解释文字，直接 loads 失败会白白丢掉有效结果
        data = parse_llm_json(text)
        if data is None:
            logger.warning("LLM 输出无法解析为 JSON，降级规则分类；原文前 300 字：%s", text[:300])
            return None
        fault_type = str(data.get("fault_type", "")).strip().lower()
        suggestion = str(data.get("suggestion", "")).strip()
        if fault_type not in FAULT_TYPES:
            fault_type = _rule_classify(f"{title} {description}")
        if not suggestion:
            return None
        return fault_type, suggestion
    except Exception as e:
        logger.warning("LLM 分析失败，降级规则分类：%s", e)
        return None


def _build_similar(tickets: list[dict], knowledge: list[dict]) -> str:
    """组装前端「相似历史工单」卡片数据（JSON 字符串）。

    条目形状与前端约定一致：{id, title, content, score, extra:{status, category}}
    - 工单：extra.category = 故障类型（前端映射成 网络/硬件/... 标签）
    - 知识：id 加 K 前缀避免与工单 ID 撞 key；extra.category=knowledge 不在前端映射表里，
      标签会回退显示 extra.status=「知识库」，从而在同一列表里区分两类参考
    """
    items = []
    for t in tickets:
        items.append({
            "id": t.get("id"),
            "title": t.get("title", ""),
            "content": str(t.get("content", ""))[:300],
            "score": t.get("score", 0),
            "extra": {"status": t.get("status", ""), "category": t.get("fault_type") or "other"},
        })
    for k in knowledge:
        items.append({
            "id": f"K{k.get('id')}",
            "title": k.get("title", ""),
            "content": str(k.get("content", ""))[:300],
            "score": k.get("score", 0),
            "extra": {"status": "知识库", "category": "knowledge"},
        })
    return json.dumps(items, ensure_ascii=False)


def run_agent(ticket_id: int | None, title: str, description: str,
              fault_type: str | None = None) -> dict:
    """工单分析入口（routes/analyze.py 调用）。

    参数：ticket_id 后端落库后的工单 ID；fault_type 用户自选类型（可选，仅兜底用）
    返回：{faultType, suggestion, similar(JSON字符串)}
    """
    query = f"{title}\n{description}"

    # 1) 只编码一次：同一向量同时服务工单检索、知识检索与自身入库
    query_vec = None
    try:
        query_vec = embed_text(query)
    except Exception as e:
        logger.warning("查询向量化失败，检索与入库降级：%s", e)

    # 2) 命中分析缓存：跳过检索与 LLM，只补一次工单向量入库
    settings = get_settings()
    cache_key = cache.analysis_key(title, description, settings.llm_model, settings.prompt_version)
    cached = cache.get_json(cache_key)
    if cached:
        logger.info("AI 分析命中缓存 ticket=%s", ticket_id)
        if ticket_id and query_vec is not None:
            vector_store.upsert_ticket(ticket_id, title, description,
                                       status="PENDING",
                                       fault_type=cached.get("faultType", ""),
                                       vector=query_vec)
        return {
            "faultType": cached.get("faultType", "other"),
            "suggestion": cached.get("suggestion", ""),
            "similar": cached.get("similar", "[]"),
        }

    # 3) RAG 召回（Milvus 没起 / 编码失败返回空列表，不影响后续分析）
    if query_vec is not None:
        tickets = vector_store.search_tickets_by_vector(
            query_vec, limit=3, exclude_id=ticket_id)
        knowledge = vector_store.search_knowledge_by_vector(query_vec, limit=3)
    else:
        tickets, knowledge = [], []

    # 4) LLM 分析，失败降级：用户自选类型 > 关键词规则
    analyzed = _llm_analyze(title, description, tickets, knowledge)
    if analyzed:
        final_type, suggestion = analyzed
    else:
        final_type = (fault_type or "").strip().lower()
        if final_type not in FAULT_TYPES:
            final_type = _rule_classify(query)
        suggestion = _rule_suggestion(final_type)

    # 5) 工单自身入库（有 ID 且有向量才入；失败不影响返回）
    if ticket_id and query_vec is not None:
        vector_store.upsert_ticket(ticket_id, title, description,
                                   status="PENDING", fault_type=final_type,
                                   vector=query_vec)

    # 6) 组装契约返回
    result = {
        "faultType": final_type,
        "suggestion": suggestion,
        "similar": _build_similar(tickets, knowledge),
    }

    # 只缓存 LLM 成功产出的结果：把规则降级结果缓存 1 小时会延迟 LLM 恢复后的体验
    if analyzed:
        cache.set_json(cache_key, result, settings.analysis_cache_ttl)
    return result