"""工单分析路由：POST /agent/analyze（prefix 在 app/main.py 挂载时加）。"""
import logging

from fastapi import APIRouter, HTTPException

from app.agent import run_agent
from app.schemas import AnalyzeRequest, AnalyzeResponse

logger = logging.getLogger(__name__)
router = APIRouter()


@router.post("/analyze", response_model=AnalyzeResponse)
def analyze_ticket(req: AnalyzeRequest):
    """接收 SpringBoot（或 Worker）发来的工单分析请求，运行 Agent 返回结构化结果。

    run_agent 内部已对 LLM / Milvus 故障做降级（规则分类 + 模板建议），
    这里只兜底未预期异常（异常原文只进日志）；返回 500 时后端 AgentClient 会容错降级。
    """
    try:
        result = run_agent(req.ticketId, req.title, req.description, req.fault_type)
        return AnalyzeResponse(**result)
    except Exception:
        logger.exception("工单分析异常")
        raise HTTPException(status_code=500, detail="工单分析失败，请稍后重试")
