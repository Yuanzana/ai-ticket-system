"""知识向量化路由：POST /agent/vectorize、POST /agent/knowledge/delete、POST /agent/ticket/sync。"""
import logging

from fastapi import APIRouter

from app.schemas import (KnowledgeDeleteRequest, KnowledgeDeleteResponse,
                         TicketSyncRequest, TicketSyncResponse,
                         VectorizeRequest, VectorizeResponse)
from app.vector_store import delete_knowledge, upsert_knowledge, upsert_ticket

logger = logging.getLogger(__name__)
router = APIRouter()


@router.post("/vectorize", response_model=VectorizeResponse)
def vectorize(req: VectorizeRequest):
    """知识新增/编辑后由后端（Outbox Worker）调用：文本向量化并 upsert 进 Milvus。

    失败（Milvus 未启动等）返回 vectorId=None 而非 500：
    后端拿到 null 会按指数退避重试，知识本身已落库，业务不受影响。
    """
    vector_id = upsert_knowledge(req.knowledgeId, req.title, req.content)
    if vector_id is None:
        logger.warning("知识向量化未成功 id=%s（Milvus 可能未启动）", req.knowledgeId)
    return VectorizeResponse(vectorId=vector_id)


@router.post("/knowledge/delete", response_model=KnowledgeDeleteResponse)
def delete_knowledge_vector(req: KnowledgeDeleteRequest):
    """知识删除后由后端调用：清理 Milvus 中对应向量，防止已删知识继续被 RAG 引用。

    Milvus 缺席时返回 success=False，后端容错忽略（业务删除已完成）。
    """
    ok = delete_knowledge(req.knowledgeId)
    return KnowledgeDeleteResponse(success=ok)


@router.post("/ticket/sync", response_model=TicketSyncResponse)
def sync_ticket(req: TicketSyncRequest):
    """工单状态 / 故障类型变更后由后端异步调用：重新编码并 upsert，刷新 Milvus 标量字段。

    否则「相似历史工单」卡片会一直显示入库时的 PENDING。Milvus 缺席返回 success=False。
    """
    ok = upsert_ticket(req.ticketId, req.title, req.description,
                       status=req.status, fault_type=req.faultType)
    return TicketSyncResponse(success=bool(ok))
