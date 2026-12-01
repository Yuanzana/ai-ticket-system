"""
对话记忆 + 会话列表单元测试（不依赖真实 Redis：用内存版假客户端替换 get_agent_redis）。
运行：python -m pytest tests -q
"""
import json

import pytest

from app import chat_memory


class FakeSettings:
    """只带 chat_memory 用到的三个配置项。"""
    chat_history_rounds = 10
    chat_max_sessions = 5
    chat_session_ttl = 60


class FakePipeline:
    def __init__(self, store):
        self.store, self.ops = store, []

    def rpush(self, key, *items):
        self.ops.append(("rpush", key, list(items)))
        return self

    def ltrim(self, key, start, end):
        self.ops.append(("ltrim", key, start, end))
        return self

    def expire(self, key, ttl):
        self.ops.append(("expire", key, ttl))
        return self

    def delete(self, *keys):
        self.ops.append(("delete", list(keys)))
        return self

    def set(self, key, value, nx=False):
        self.ops.append(("set", key, value, nx))
        return self

    def exists(self, key):
        self.ops.append(("exists", key))
        return self

    def llen(self, key):
        self.ops.append(("llen", key))
        return self

    def get(self, key):
        self.ops.append(("get", key))
        return self

    def execute(self):
        results = []
        for op in self.ops:
            kind = op[0]
            if kind == "rpush":
                self.store.setdefault(op[1], []).extend(op[2])
            elif kind == "ltrim":
                _, key, start, end = op
                self.store[key] = self.store[key][start:end + 1] if end != -1 else self.store[key][start:]
            elif kind == "expire":
                pass
            elif kind == "delete":
                for key in op[1]:
                    self.store.pop(key, None)
            elif kind == "set":
                _, key, value, nx = op
                if not nx or key not in self.store:
                    self.store[key] = value
            elif kind == "exists":
                results.append(1 if op[1] in self.store else 0)
            elif kind == "llen":
                results.append(len(self.store.get(op[1], [])))
            elif kind == "get":
                results.append(self.store.get(op[1]))
        return results


class FakeRedis:
    def __init__(self):
        self.store = {}

    def lrange(self, key, start, end):
        data = list(self.store.get(key, []))
        return data[start:end + 1] if end != -1 else data[start:]

    def lrem(self, key, count, value):
        data = self.store.get(key, [])
        if value in data:
            data.remove(value)
            return 1
        return 0

    def expire(self, key, ttl):
        return key in self.store

    def delete(self, *keys):
        return sum(1 for key in keys if self.store.pop(key, None) is not None)

    def exists(self, key):
        return 1 if key in self.store else 0

    def llen(self, key):
        return len(self.store.get(key, []))

    def get(self, key):
        value = self.store.get(key)
        return value if value is not None else None

    def set(self, key, value, nx=False):
        if not nx or key not in self.store:
            self.store[key] = value

    def pipeline(self, transaction=True):
        return FakePipeline(self.store)


@pytest.fixture
def fake_redis(monkeypatch):
    fake = FakeRedis()
    monkeypatch.setattr(chat_memory, "get_agent_redis", lambda: fake)
    monkeypatch.setattr(chat_memory, "get_settings", lambda: FakeSettings())
    return fake


def test_key_rejects_unsafe_session_id():
    assert chat_memory._key("sess-123_abc.:-") == "chat:session:sess-123_abc.:-"
    assert chat_memory._key("") is None
    assert chat_memory._key("has space") is None
    assert chat_memory._key("x" * 129) is None
    assert chat_memory._key("a/b") is None
    assert chat_memory._index_key("7") == "chat:user:7:sessions"
    assert chat_memory._index_key("abc") is None
    assert chat_memory._index_key(0) is None
    assert chat_memory._index_key(None) is None


def test_append_and_load_round_trip(fake_redis):
    chat_memory.append_turn("s1", "你好", "你好，有什么可以帮你")
    chat_memory.append_turn("s1", "暗号是蓝鲸42", "好的，记住了")
    history = chat_memory.load_history("s1")
    assert history == [
        {"role": "user", "content": "你好"},
        {"role": "assistant", "content": "你好，有什么可以帮你"},
        {"role": "user", "content": "暗号是蓝鲸42"},
        {"role": "assistant", "content": "好的，记住了"},
    ]


def test_history_is_trimmed_to_max_rounds(fake_redis, monkeypatch):
    monkeypatch.setattr(chat_memory, "get_settings",
                        lambda: type("S", (), {"chat_history_rounds": 2, "chat_max_sessions": 5,
                                               "chat_session_ttl": 60})())
    for i in range(5):
        chat_memory.append_turn("s2", f"u{i}", f"a{i}")
    history = chat_memory.load_history("s2")
    # 只保留最近 2 轮 = 4 条
    assert [h["content"] for h in history] == ["u3", "a3", "u4", "a4"]


def test_clear_removes_session(fake_redis):
    chat_memory.append_turn("s3", "q", "r")
    assert chat_memory.load_history("s3")
    assert chat_memory.clear("s3") is True
    assert chat_memory.load_history("s3") == []
    assert chat_memory.clear("s3") is False  # 已经不存在


def test_load_history_skips_malformed_entries(fake_redis):
    fake_redis.store["chat:session:s4"] = [
        json.dumps({"role": "user", "content": "ok"}),
        "not-json",
        json.dumps({"role": "tool", "content": "ignored"}),
        json.dumps({"role": "assistant", "content": ""}),
    ]
    assert chat_memory.load_history("s4") == [{"role": "user", "content": "ok"}]


def test_degrades_when_redis_unavailable(monkeypatch):
    monkeypatch.setattr(chat_memory, "get_agent_redis", lambda: None)
    assert chat_memory.load_history("s5") == []
    assert chat_memory.load_history("s5", user_id=1) == []
    chat_memory.append_turn("s5", "q", "r", user_id=1)  # 不应抛异常
    assert chat_memory.register_session(1, "s5", "q") == []
    assert chat_memory.list_sessions(1) == []
    assert chat_memory.owns_session(1, "s5") is False
    assert chat_memory.exists("s5") is False
    assert chat_memory.clear("s5") is False


def test_session_list_keeps_five_most_recent(fake_redis):
    # 用户 7 连开 6 个会话：第 6 个登记时应删掉最早的 s1（记忆 + 元信息 + 列表项）
    for i in range(1, 7):
        chat_memory.append_turn(f"s{i}", f"第{i}个会话的问题", f"回答{i}", user_id=7)
    sessions = chat_memory.list_sessions(7)
    assert [s["sessionId"] for s in sessions] == ["s6", "s5", "s4", "s3", "s2"]
    assert sessions[0]["title"] == "第6个会话的问题"
    assert sessions[0]["messageCount"] == 2
    assert sessions[0]["updatedAt"] > 0
    assert chat_memory.load_history("s1") == []
    assert "chat:meta:s1" not in fake_redis.store
    # 其他用户看不到用户 7 的列表
    assert chat_memory.list_sessions(8) == []


def test_switching_back_moves_session_to_front_and_keeps_title(fake_redis):
    chat_memory.append_turn("a", "第一个问题", "r", user_id=1)
    chat_memory.append_turn("b", "第二个问题", "r", user_id=1)
    assert [s["sessionId"] for s in chat_memory.list_sessions(1)] == ["b", "a"]
    chat_memory.append_turn("a", "追问", "r2", user_id=1)
    sessions = chat_memory.list_sessions(1)
    assert [s["sessionId"] for s in sessions] == ["a", "b"]
    assert sessions[0]["title"] == "第一个问题"  # 标题仍是首句
    assert sessions[0]["messageCount"] == 4


def test_session_ownership(fake_redis):
    chat_memory.append_turn("mine", "我的问题", "r", user_id=1)
    assert chat_memory.owns_session(1, "mine") is True
    assert chat_memory.owns_session(2, "mine") is False
    # 用户 2 读用户 1 的会话：空
    assert chat_memory.load_history("mine", user_id=2) == []
    assert chat_memory.load_history("mine", user_id=1)
    assert chat_memory.exists("mine") is True
    # 不带 userId 的旧调用不校验归属
    assert chat_memory.owns_session(None, "mine") is True


def test_list_sessions_drops_expired_ids(fake_redis):
    chat_memory.append_turn("alive", "q", "r", user_id=3)
    fake_redis.store["chat:user:3:sessions"] = ["alive", "ghost"]
    sessions = chat_memory.list_sessions(3)
    assert [s["sessionId"] for s in sessions] == ["alive"]
    assert fake_redis.store["chat:user:3:sessions"] == ["alive"]  # 顺手清理


def test_clear_removes_from_session_list(fake_redis):
    chat_memory.append_turn("x", "q", "r", user_id=4)
    assert chat_memory.list_sessions(4)
    assert chat_memory.clear("x", user_id=4) is True
    assert chat_memory.list_sessions(4) == []
    assert chat_memory.load_history("x") == []


def test_clear_rejects_session_of_another_user(fake_redis):
    """拿到别人的 sessionId 也不能删（读早就挡住了，删除同样要校验归属）。"""
    chat_memory.append_turn("mine", "我的问题", "r", user_id=1)
    assert chat_memory.clear("mine", user_id=2) is False
    assert chat_memory.exists("mine") is True
    assert chat_memory.load_history("mine", user_id=1)
    assert chat_memory.clear("mine", user_id=1) is True
