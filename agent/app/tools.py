"""
分析侧检索工具（langchain_core.tools 的 @tool 装饰器）。

把向量检索包装成标准 Tool：
- 工单分析流水线（agent.py）通过 .invoke() 调用，拿相似工单 / 知识做 RAG
- 同一组工具也能直接挂给对话 Agent 复用，避免重复实现
工具统一返回 JSON 字符串（含 success 标记），方便 LLM 与代码两侧消费。
"""
import json

from langchain_core.tools import tool

from app import vector_store


@tool
def search_similar_tickets(query: str, exclude_ticket_id: int = 0) -> str:
    """按语义检索相似历史工单。query 为故障描述文本；exclude_ticket_id 用于排除工单自身。
    返回 JSON：{success, items:[{id,title,content,status,fault_type,score}]}"""
    try:
        items = vector_store.search_tickets(
            query, limit=3, exclude_id=exclude_ticket_id or None)
        return json.dumps({"success": True, "items": items}, ensure_ascii=False)
    except Exception as e:
        return json.dumps({"success": False, "error": str(e), "items": []}, ensure_ascii=False)


@tool
def search_similar_knowledge(query: str) -> str:
    """按语义检索运维知识库（RAG 召回）。query 为故障描述或问题文本。
    返回 JSON：{success, items:[{id,title,content,score}]}"""
    try:
        items = vector_store.search_knowledge(query, limit=3)
        return json.dumps({"success": True, "items": items}, ensure_ascii=False)
    except Exception as e:
        return json.dumps({"success": False, "error": str(e), "items": []}, ensure_ascii=False)