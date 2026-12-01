"""
模型工厂：LLM 与本地 Embedding 的懒加载单例。

- get_llm(): ChatOpenAI 走 OpenAI 兼容协议，.env 改 OPENAI_API_BASE
  即可切换 DeepSeek / 通义 / 智谱等国产大模型，无需换包换代码
- get_embeddings(): HuggingFaceEmbeddings 加载本地 all-MiniLM-L6-v2（384 维），
  模型文件已缓存在 app/models/ 下，离线可用
- 都用懒加载：首次调用才初始化，避免服务启动就加载大模型拖慢启动

并发要点：lru_cache 在并发首次调用时可能执行多次（两个线程同时未命中），
而 embedding 模型加载一次约 20-40s、占数百 MB 内存，重复加载代价很高。
因此 embedding 改用「双检锁 + 模块级单例」，保证任何情况下只加载一份。

CPU 推理受 GIL 限制：多个线程同时 encode 不会更快，只会互相争用；
用信号量把同一进程的并发编码限制在 EMBEDDING_MAX_CONCURRENCY（默认 2）以内。
要提升吞吐应增加 uvicorn 进程数（AGENT_WORKERS），而不是放开并发。
"""
import os
import threading

from langchain_huggingface import HuggingFaceEmbeddings
from langchain_openai import ChatOpenAI

from app.config import get_settings
from functools import lru_cache

_EMBEDDING_LOCK = threading.Lock()
_embeddings: HuggingFaceEmbeddings | None = None
_embed_semaphore: threading.Semaphore | None = None


@lru_cache
def get_llm() -> ChatOpenAI:
    """对话 / 分析用的大模型。temperature 压低，保证分类与建议稳定。"""
    s = get_settings()
    return ChatOpenAI(
        model=s.llm_model,
        api_key=s.openai_api_key,
        base_url=s.openai_api_base,
        temperature=s.llm_temperature,
        timeout=s.llm_timeout,
        max_retries=s.llm_max_retries,  # 网络抖动重试；次数与超时共同构成调用预算
    )


def get_embeddings() -> HuggingFaceEmbeddings:
    """本地向量化模型（进程内单例，双检锁保证只加载一次）。"""
    global _embeddings
    if _embeddings is not None:
        return _embeddings
    with _EMBEDDING_LOCK:
        if _embeddings is None:
            s = get_settings()
            # 万一模型目录被清掉需要重新下载，走国内镜像
            os.environ.setdefault("HF_ENDPOINT", s.hf_endpoint)
            _embeddings = HuggingFaceEmbeddings(
                model_name=s.embedding_model_abs,
                model_kwargs={"device": s.embedding_device},
                encode_kwargs={"normalize_embeddings": True},
            )
    return _embeddings


def _semaphore() -> threading.Semaphore:
    global _embed_semaphore
    if _embed_semaphore is None:
        _embed_semaphore = threading.Semaphore(max(1, get_settings().embedding_max_concurrency))
    return _embed_semaphore


def embed_text(text: str) -> list[float]:
    """便捷函数：单段文本 -> 384 维向量。检索 / 入库统一走这里（受并发信号量保护）。"""
    with _semaphore():
        return get_embeddings().embed_query(text)
