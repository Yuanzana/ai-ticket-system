"""
JSON 缓存与缓存键工具。

所有方法在 Redis 不可用时静默降级（返回 None / 不写入），
调用方按「未命中」处理即可，不额外增加分支。

缓存写入 Agent 独占 Redis（未配置独占实例时与队列共用共享实例）。
"""
import hashlib
import json
import logging

from app.redis_client import get_agent_redis

logger = logging.getLogger(__name__)


def sha256_text(text: str) -> str:
    return hashlib.sha256((text or "").encode("utf-8")).hexdigest()


def analysis_key(title: str, description: str, model: str, prompt_version: str) -> str:
    """AI 分析结果缓存键：标题+描述+模型+提示词版本，任一变化自然失效。"""
    digest = sha256_text(f"{title}\n{description}")
    return f"ticket:ai:{model}:{prompt_version}:{digest}"


def rag_key(collection: str, query: str, limit: int, expr: str = "") -> str:
    """RAG 检索结果缓存键。"""
    digest = sha256_text(f"{query}|{expr}")
    return f"ticket:rag:{collection}:{limit}:{digest}"


def get_json(key: str):
    client = get_agent_redis()
    if client is None:
        return None
    try:
        raw = client.get(key)
        if raw is None:
            return None
        return json.loads(raw)
    except Exception as e:
        logger.debug("读取缓存失败 key=%s：%s", key, e)
        return None


def set_json(key: str, value, ttl_seconds: int) -> None:
    client = get_agent_redis()
    if client is None:
        return
    try:
        client.set(key, json.dumps(value, ensure_ascii=False), ex=max(1, int(ttl_seconds)))
    except Exception as e:
        logger.debug("写入缓存失败 key=%s：%s", key, e)
