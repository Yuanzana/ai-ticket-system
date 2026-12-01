"""
对话记忆（多轮上下文 + 会话列表）—— 存在 Agent 独占 Redis 中。

存储模型（三把 key，均带 TTL）：
- chat:session:{sessionId}        LIST   按时间顺序的消息，元素 JSON {"role","content","ts"}
- chat:meta:{sessionId}           STRING 会话元信息 JSON {"title","updatedAt"}（标题 = 首句前 30 字）
- chat:user:{userId}:sessions     LIST   该用户的会话 ID，最近使用在前，最多 chat_max_sessions 个

约定：
- 只存用户原话与 AI 回复正文，不存工具调用报文：几轮工具链就会把上下文 token 撑爆，
  工具链面板只展示当轮即可
- 每个会话最多保留 chat_history_rounds 轮（1 轮 = 用户一句 + AI 一句），超出裁掉最早的
- 每个用户最多保留 chat_max_sessions 个会话；新会话登记时超出的最早会话连同记忆一起删除
- 每次读写都续期 chat_session_ttl，长期不用的会话自然过期，列表读取时顺手剔除已过期的 ID
- 会话归属：带 userId 读取时校验 sessionId 在该用户的列表里，看不到别人的会话
- Redis 不可用时全部静默降级：读返回空列表（退化为无记忆），写跳过，不影响回答

sessionId 是前端生成的字符串，这里做长度 / 字符白名单校验，防止拼出异常 key。
"""
import json
import logging
import re
import time

from app.config import get_settings
from app.redis_client import get_agent_redis

logger = logging.getLogger(__name__)

_KEY_PREFIX = "chat:session:"
_META_PREFIX = "chat:meta:"
_USER_PREFIX = "chat:user:"
_SAFE_ID = re.compile(r"^[A-Za-z0-9_\-.:]{1,128}$")
_TITLE_MAX_LEN = 30


def _key(session_id: str) -> str | None:
    sid = (session_id or "").strip()
    if not _SAFE_ID.match(sid):
        return None
    return f"{_KEY_PREFIX}{sid}"


def _meta_key(session_id: str) -> str | None:
    sid = (session_id or "").strip()
    if not _SAFE_ID.match(sid):
        return None
    return f"{_META_PREFIX}{sid}"


def _index_key(user_id) -> str | None:
    """用户会话列表的 key；userId 非法（空 / 非正整数）时返回 None 表示不做归属管理。"""
    try:
        uid = int(user_id)
    except (TypeError, ValueError):
        return None
    if uid <= 0:
        return None
    return f"{_USER_PREFIX}{uid}:sessions"


def _ttl(settings) -> int:
    return max(60, settings.chat_session_ttl)


def owns_session(user_id, session_id: str) -> bool:
    """sessionId 是否在该用户的会话列表里。未指定 userId 时不做归属校验（兼容旧调用）。"""
    if user_id is None:
        return True
    index = _index_key(user_id)
    key = _key(session_id)
    if not index or not key:
        return False
    client = get_agent_redis()
    if client is None:
        return False
    try:
        return session_id in client.lrange(index, 0, -1)
    except Exception as e:
        logger.debug("校验会话归属失败 sid=%s：%s", session_id, e)
        return False


def exists(session_id: str) -> bool:
    """会话是否已有记忆（用于区分"全新会话"和"不属于当前用户的已有会话"）。Redis 不可用返回 False。"""
    key = _key(session_id)
    if not key:
        return False
    client = get_agent_redis()
    if client is None:
        return False
    try:
        return bool(client.exists(key))
    except Exception:
        return False


def load_history(session_id: str, user_id=None) -> list[dict]:
    """按时间顺序返回 [{role, content}]；无记忆 / 不属于该用户 / Redis 不可用返回 []。"""
    key = _key(session_id)
    if not key or not owns_session(user_id, session_id):
        return []
    client = get_agent_redis()
    if client is None:
        return []
    try:
        raw_items = client.lrange(key, 0, -1)
        client.expire(key, _ttl(get_settings()))
    except Exception as e:
        logger.debug("读取对话记忆失败 sid=%s：%s", session_id, e)
        return []
    history = []
    for raw in raw_items:
        try:
            item = json.loads(raw)
        except Exception:
            continue
        role = item.get("role")
        content = str(item.get("content") or "").strip()
        if role in ("user", "assistant") and content:
            history.append({"role": role, "content": content})
    return history


def append_turn(session_id: str, user_text: str, assistant_text: str, user_id=None) -> None:
    """追加一轮对话并裁剪到最近 N 轮、续期 TTL；带 userId 时把会话登记到该用户的会话列表。失败只记 debug 日志。"""
    key = _key(session_id)
    if not key:
        return
    client = get_agent_redis()
    if client is None:
        return
    settings = get_settings()
    now = int(time.time())
    items = [
        json.dumps({"role": "user", "content": user_text, "ts": now}, ensure_ascii=False),
        json.dumps({"role": "assistant", "content": assistant_text, "ts": now}, ensure_ascii=False),
    ]
    try:
        pipe = client.pipeline(transaction=True)
        pipe.rpush(key, *items)
        pipe.ltrim(key, -settings.chat_history_rounds * 2, -1)
        pipe.expire(key, _ttl(settings))
        pipe.execute()
    except Exception as e:
        logger.debug("写入对话记忆失败 sid=%s：%s", session_id, e)
        return
    if user_id is not None:
        register_session(user_id, session_id, user_text)


def register_session(user_id, session_id: str, title: str) -> list[str]:
    """把会话放到用户列表最前面；超过 chat_max_sessions 时删除最早的会话（记忆 + 元信息）。
    返回被删除的 sessionId 列表（便于测试 / 日志）。"""
    key = _key(session_id)
    meta_key = _meta_key(session_id)
    index = _index_key(user_id)
    if not key or not meta_key or not index:
        return []
    client = get_agent_redis()
    if client is None:
        return []
    settings = get_settings()
    max_sessions = max(1, settings.chat_max_sessions)
    ttl = _ttl(settings)
    now = int(time.time())
    try:
        existing = [s for s in client.lrange(index, 0, -1) if s != session_id]
        ordered = [session_id] + existing
        dropped = ordered[max_sessions:]
        kept = ordered[:max_sessions]
        # 标题只在首次登记时取首句，之后保留；updatedAt 每轮刷新
        prev_meta: dict = {}
        try:
            prev_meta = json.loads(client.get(meta_key) or "{}")
        except Exception:
            prev_meta = {}
        clean_title = " ".join(str(title or "").split())[:_TITLE_MAX_LEN] or "新会话"
        meta = json.dumps(
            {"title": prev_meta.get("title") or clean_title, "updatedAt": now},
            ensure_ascii=False,
        )
        pipe = client.pipeline(transaction=True)
        pipe.delete(index)
        if kept:
            pipe.rpush(index, *kept)
        pipe.expire(index, ttl)
        pipe.set(meta_key, meta)
        pipe.expire(meta_key, ttl)
        for sid in dropped:
            dropped_key = _key(sid)
            dropped_meta = _meta_key(sid)
            if dropped_key:
                pipe.delete(dropped_key)
            if dropped_meta:
                pipe.delete(dropped_meta)
        pipe.execute()
        if dropped:
            logger.info("会话数超过 %d，已删除最早会话：%s", max_sessions, dropped)
        return dropped
    except Exception as e:
        logger.debug("登记会话失败 uid=%s sid=%s：%s", user_id, session_id, e)
        return []


def list_sessions(user_id) -> list[dict]:
    """返回该用户的会话列表（最近使用在前）：[{sessionId,title,updatedAt,messageCount}]。
    顺手剔除列表里已过期（记忆 key 不存在）的 ID。Redis 不可用返回 []。"""
    index = _index_key(user_id)
    if not index:
        return []
    client = get_agent_redis()
    if client is None:
        return []
    try:
        sids = [s for s in client.lrange(index, 0, -1) if _key(s)]
        if not sids:
            return []
        pipe = client.pipeline(transaction=True)
        for sid in sids:
            pipe.exists(_key(sid))
            pipe.llen(_key(sid))
            pipe.get(_meta_key(sid))
        flat = pipe.execute()
        sessions: list[dict] = []
        stale: list[str] = []
        for i, sid in enumerate(sids):
            exists, count, meta_raw = flat[3 * i], flat[3 * i + 1], flat[3 * i + 2]
            if not exists:
                stale.append(sid)
                continue
            try:
                meta = json.loads(meta_raw or "{}")
            except Exception:
                meta = {}
            sessions.append({
                "sessionId": sid,
                "title": meta.get("title") or "新会话",
                "updatedAt": int(meta.get("updatedAt") or 0),
                "messageCount": int(count or 0),
            })
        for sid in stale:
            client.lrem(index, 0, sid)
        client.expire(index, _ttl(get_settings()))
        return sessions
    except Exception as e:
        logger.debug("读取会话列表失败 uid=%s：%s", user_id, e)
        return []


def clear(session_id: str, user_id=None) -> bool:
    """删除会话：记忆 + 元信息，并从用户列表移除。返回是否有东西被删除。

    带 userId 时先校验归属：读接口早就在校验了，删除接口若不校验，
    拿到别人的 sessionId 就能把对方的对话清掉（写操作比读更危险）。
    """
    key = _key(session_id)
    meta_key = _meta_key(session_id)
    if not key:
        return False
    if user_id is not None and not owns_session(user_id, session_id):
        return False
    client = get_agent_redis()
    if client is None:
        return False
    index = _index_key(user_id) if user_id is not None else None
    removed = False
    try:
        if client.delete(key):
            removed = True
        if client.delete(meta_key):
            removed = True
        if index and client.lrem(index, 0, session_id):
            removed = True
    except Exception as e:
        logger.debug("清空对话记忆失败 sid=%s：%s", session_id, e)
    return removed
