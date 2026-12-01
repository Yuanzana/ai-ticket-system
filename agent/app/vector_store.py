"""
Milvus 向量库封装。

两个集合（主键都用业务 ID，upsert 天然幂等，重复向量化不会产生脏数据）：
- knowledge：知识库向量。字段 id(=knowledgeId) / vector / title / content
- tickets  ：历史工单向量。字段 id(=ticketId) / vector / title / content / status / fault_type

设计要点：
- 显式 schema（pymilvus.DataType）+ COSINE 度量，384 维对应 all-MiniLM-L6-v2
- 全部操作容错：Milvus 未启动时只记日志、返回空结果 / None，
  让上层（分析 / 对话）能降级运行，而不是整个服务崩掉
- numpy 负责向量归一化与余弦计算（入库前统一单位向量，相似度即点积）
- 所有远程调用带 10s 超时，避免 Milvus 假死时长期挂住工作线程
- 检索既支持文本（内部编码）也支持「传入已有向量」，供工单分析复用同一次 embedding
"""
import logging
import threading

import numpy as np
from pymilvus import DataType, MilvusClient

from app import cache
from app.config import get_settings
from app.llm import embed_text

logger = logging.getLogger(__name__)

# 客户端单例 + 锁：Milvus 可能晚于本服务启动，允许运行期重连
_client: MilvusClient | None = None
_lock = threading.Lock()
_collections_ready = False


def _invalidate() -> None:
    """连接 / 集合状态失效：Milvus 重启或数据卷重建后，丢弃旧客户端并允许重建集合。

    没有这一步时，旧客户端与 _collections_ready=True 会一直被复用，
    所有操作持续失败直到重启 Agent——Milvus 恢复后服务无法自愈。
    """
    global _client, _collections_ready
    with _lock:
        _client = None
        _collections_ready = False


def get_client() -> MilvusClient | None:
    """懒连接 Milvus；连不上返回 None（上层降级），下次调用会再试。"""
    global _client
    if _client is not None:
        return _client
    with _lock:
        if _client is None:
            try:
                _client = MilvusClient(uri=get_settings().milvus_uri)
            except Exception as e:
                logger.warning("Milvus 连接失败（%s），向量功能降级", e)
                return None
    return _client


def _trunc(text: str, max_bytes: int) -> str:
    """VARCHAR 限长按字节算（中文 UTF-8 占 3 字节），超长安全截断防插入报错。"""
    raw = (text or "").encode("utf-8")
    if len(raw) <= max_bytes:
        return text or ""
    return raw[:max_bytes].decode("utf-8", errors="ignore")


def _normalize(vec: list[float]) -> list[float]:
    """numpy 归一化成单位向量：COSINE 度量下更稳，也方便本地复算相似度。"""
    arr = np.asarray(vec, dtype=np.float32)
    norm = float(np.linalg.norm(arr))
    if norm == 0:
        return arr.tolist()
    return (arr / norm).tolist()


def cosine_similarity(a: list[float], b: list[float]) -> float:
    """本地余弦相似度（调试 / 校验用）：单位向量点积。"""
    va, vb = np.asarray(a, dtype=np.float32), np.asarray(b, dtype=np.float32)
    denom = float(np.linalg.norm(va) * np.linalg.norm(vb))
    return float(np.dot(va, vb) / denom) if denom else 0.0


def ensure_collections() -> bool:
    """建集合 + 向量索引（幂等）。服务启动时调一次；失败只告警不抛。"""
    global _collections_ready
    client = get_client()
    if client is None:
        return False
    if _collections_ready:
        return True
    s = get_settings()
    try:
        with _lock:
            if _collections_ready:
                return True
            # ---- knowledge 集合 ----
            if not client.has_collection(s.milvus_knowledge_collection):
                schema = client.create_schema(auto_id=False, enable_dynamic_field=True)
                schema.add_field("id", DataType.INT64, is_primary=True)  # = knowledgeId
                schema.add_field("vector", DataType.FLOAT_VECTOR, dim=s.embedding_dim)
                schema.add_field("title", DataType.VARCHAR, max_length=512)
                schema.add_field("content", DataType.VARCHAR, max_length=8192)
                index = client.prepare_index_params()
                index.add_index(field_name="vector", index_type="AUTOINDEX", metric_type="COSINE")
                client.create_collection(s.milvus_knowledge_collection, schema=schema, index_params=index)
            # ---- tickets 集合 ----
            if not client.has_collection(s.milvus_ticket_collection):
                schema = client.create_schema(auto_id=False, enable_dynamic_field=True)
                schema.add_field("id", DataType.INT64, is_primary=True)  # = ticketId
                schema.add_field("vector", DataType.FLOAT_VECTOR, dim=s.embedding_dim)
                schema.add_field("title", DataType.VARCHAR, max_length=512)
                schema.add_field("content", DataType.VARCHAR, max_length=8192)
                schema.add_field("status", DataType.VARCHAR, max_length=32)
                schema.add_field("fault_type", DataType.VARCHAR, max_length=64)
                index = client.prepare_index_params()
                index.add_index(field_name="vector", index_type="AUTOINDEX", metric_type="COSINE")
                client.create_collection(s.milvus_ticket_collection, schema=schema, index_params=index)
            _collections_ready = True
        return True
    except Exception as e:
        logger.warning("Milvus 集合初始化失败：%s", e)
        _invalidate()
        return False


def _embed_or_none(text: str) -> list[float] | None:
    """编码文本；失败返回 None，让调用方决定降级而不是抛异常。"""
    try:
        return _normalize(embed_text(text))
    except Exception as e:
        logger.warning("文本向量化失败，向量功能降级：%s", e)
        return None


def upsert_knowledge(knowledge_id: int, title: str, content: str,
                     vector: list[float] | None = None) -> str | None:
    """知识向量化入库（新增 / 编辑都走这里，主键相同即覆盖）。返回向量 ID 字符串。

    vector 可传入已有向量以避免重复编码；不传则内部按 title+content 编码。
    """
    client = get_client()
    if client is None or not ensure_collections():
        return None
    s = get_settings()
    try:
        vec = _normalize(vector) if vector is not None else _embed_or_none(f"{title}\n{content}")
        if vec is None:
            return None
        client.upsert(
            collection_name=s.milvus_knowledge_collection,
            data=[{
                "id": int(knowledge_id),
                "vector": vec,
                "title": _trunc(title, 512),
                "content": _trunc(content, 8192),
            }],
            timeout=s.milvus_timeout,
        )
        # 主键即业务 ID，向量 ID 直接用它的字符串形式，后端回填 knowledge.vector_id
        return str(knowledge_id)
    except Exception as e:
        logger.warning("知识向量化失败 id=%s：%s", knowledge_id, e)
        _invalidate()
        return None


def upsert_ticket(ticket_id: int, title: str, description: str,
                  status: str = "PENDING", fault_type: str = "",
                  vector: list[float] | None = None) -> bool:
    """工单分析完成后把工单本身也向量化入库，供后续工单做相似检索。

    vector 可复用分析时已经算好的查询向量（query 与 title+description 同构），
    从而把单次分析的编码次数从 3 次降到 1 次。
    """
    client = get_client()
    if client is None or not ensure_collections():
        return False
    s = get_settings()
    try:
        vec = _normalize(vector) if vector is not None else _embed_or_none(f"{title}\n{description}")
        if vec is None:
            return False
        client.upsert(
            collection_name=s.milvus_ticket_collection,
            data=[{
                "id": int(ticket_id),
                "vector": vec,
                "title": _trunc(title, 512),
                "content": _trunc(description, 8192),
                "status": _trunc(status, 32),
                "fault_type": _trunc(fault_type, 64),
            }],
            timeout=s.milvus_timeout,
        )
        return True
    except Exception as e:
        logger.warning("工单向量化失败 id=%s：%s", ticket_id, e)
        _invalidate()
        return False


def _search_vec(collection: str, vec: list[float], limit: int,
                output_fields: list[str], expr: str = "") -> list[dict]:
    """按已有向量做 COSINE topK 检索。失败返回空列表。"""
    client = get_client()
    if client is None or not ensure_collections():
        return []
    s = get_settings()
    try:
        hits = client.search(
            collection_name=collection,
            data=[_normalize(vec)],
            limit=limit,
            output_fields=output_fields,
            filter=expr,
            search_params={"metric_type": "COSINE"},
            timeout=s.milvus_timeout,
        )
        results = []
        for hit in hits[0]:
            entity = hit.get("entity", {})
            results.append({
                "id": hit.get("id"),
                # COSINE 度量下 distance 即余弦相似度，保留 4 位小数给前端展示
                "score": round(float(hit.get("distance", 0.0)), 4),
                **entity,
            })
        return results
    except Exception as e:
        logger.warning("Milvus 检索失败 collection=%s：%s", collection, e)
        _invalidate()
        return []


def _search(collection: str, query: str, limit: int,
            output_fields: list[str], expr: str = "") -> list[dict]:
    """文本语义检索：文本 -> 向量 -> topK。失败返回空列表。

    结果缓存 10 分钟：同一问题反复提交/追问时省掉一次 embedding 与 Milvus 查询；
    Redis 不可用时自动退化为直查。
    """
    cache_key = cache.rag_key(collection, query, limit, expr)
    hit = cache.get_json(cache_key)
    if hit is not None:
        return hit

    vec = _embed_or_none(query)
    if vec is None:
        return []
    results = _search_vec(collection, vec, limit, output_fields, expr)
    cache.set_json(cache_key, results, get_settings().rag_cache_ttl)
    return results


def search_tickets(query: str, limit: int = 3, exclude_id: int | None = None) -> list[dict]:
    """相似历史工单检索（文本入口）；exclude_id 排除当前正在分析的工单自身。"""
    expr = f"id != {int(exclude_id)}" if exclude_id else ""
    return _search(get_settings().milvus_ticket_collection, query, limit,
                   ["title", "content", "status", "fault_type"], expr)


def search_tickets_by_vector(vec: list[float], limit: int = 3,
                             exclude_id: int | None = None) -> list[dict]:
    """相似历史工单检索（向量入口）：供分析链路复用查询向量，避免重复编码。"""
    expr = f"id != {int(exclude_id)}" if exclude_id else ""
    return _search_vec(get_settings().milvus_ticket_collection, vec, limit,
                       ["title", "content", "status", "fault_type"], expr)


def search_knowledge(query: str, limit: int = 3) -> list[dict]:
    """知识库语义检索（RAG 召回，文本入口）。"""
    return _search(get_settings().milvus_knowledge_collection, query, limit,
                   ["title", "content"])


def search_knowledge_by_vector(vec: list[float], limit: int = 3) -> list[dict]:
    """知识库语义检索（向量入口）：与工单检索共享同一次 embedding。"""
    return _search_vec(get_settings().milvus_knowledge_collection, vec, limit,
                       ["title", "content"])


def delete_knowledge(knowledge_id: int) -> bool:
    """删除知识向量（后端删除知识时回调）。"""
    client = get_client()
    if client is None:
        return False
    s = get_settings()
    try:
        client.delete(s.milvus_knowledge_collection, ids=[int(knowledge_id)],
                      timeout=s.milvus_timeout)
        return True
    except Exception as e:
        logger.warning("删除知识向量失败 id=%s：%s", knowledge_id, e)
        _invalidate()
        return False
