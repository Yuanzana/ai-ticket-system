"""
Redis 客户端单例（懒连接、可降级）。

Agent 侧有两类 Redis：
- 共享实例（redis_url，6380）：与后端共用，Agent 只用它消费任务 Stream（生产者是后端）
- Agent 独占实例（agent_redis_url，6381，noeviction）：对话记忆、分析结果缓存、RAG 缓存。
  独占的意义：后端那边内存紧张 / 重建容器不会波及 Agent 的记忆与缓存，
  且可以用 noeviction 保证记忆和结果不会被静默淘汰（靠 TTL 自然过期）。
  未配置 agent_redis_url 时回落到共享实例，行为与旧版一致。

Redis 不可用时所有调用方返回 None / 跳过缓存，业务继续按原逻辑运行。
"""
import logging
import threading
import time

import redis

from app.config import get_settings

logger = logging.getLogger(__name__)

_clients: dict[str, redis.Redis | None] = {}
_failed_at: dict[str, float] = {}
_lock = threading.Lock()
# 连接失败后的冷却时间：期间直接返回 None，避免独占实例宕机时每个请求都白等 2s 连接超时
_RETRY_COOLDOWN_SECONDS = 30.0


def _connect(url: str) -> redis.Redis | None:
    try:
        client = redis.Redis.from_url(
            url,
            decode_responses=True,
            socket_timeout=2,
            socket_connect_timeout=2,
        )
        client.ping()
        # 日志里隐去密码部分：redis://:pwd@host → redis://***@host
        safe_url = url
        if "@" in url:
            scheme, rest = url.split("://", 1)
            safe_url = f"{scheme}://***@{rest.split('@', 1)[1]}"
        logger.info("Redis 已连接：%s", safe_url)
        return client
    except Exception as e:
        logger.warning("Redis 不可用（%s），缓存 / 队列 / 记忆降级", e)
        return None


def _get(name: str, url: str) -> redis.Redis | None:
    """返回可用客户端；连接失败返回 None，冷却期内不再重试，冷却后下次调用再试。"""
    if _clients.get(name) is not None:
        return _clients[name]
    with _lock:
        if _clients.get(name) is None:
            last_failed = _failed_at.get(name, 0.0)
            if time.monotonic() - last_failed < _RETRY_COOLDOWN_SECONDS:
                return None
            client = _connect(url)
            if client is None:
                _failed_at[name] = time.monotonic()
                return None
            _clients[name] = client
    return _clients[name]


def get_redis() -> redis.Redis | None:
    """共享实例：任务 Stream（worker.py 消费）与 /health 探活。"""
    return _get("shared", get_settings().redis_url)


def get_agent_redis() -> redis.Redis | None:
    """Agent 独占实例：对话记忆 + 结果缓存。未配置时回落到共享实例。"""
    settings = get_settings()
    url = (settings.agent_redis_url or "").strip() or settings.redis_url
    return _get("agent" if settings.agent_redis_url else "shared", url)
