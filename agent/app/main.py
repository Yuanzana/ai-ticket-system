"""
FastAPI 应用组装：挂载业务路由（统一 /agent 前缀，与后端 AgentClient 对齐）。

- /agent/analyze          工单分析（同步链路 / Worker 都可调用）
- /agent/chat             AI 对话（工具调用链）
- /agent/vectorize        知识向量化（Outbox Worker）
- /agent/knowledge/delete 知识向量删除
- /agent/ticket/sync      工单标量同步
- /health、/              健康检查（含依赖状态；后端 Actuator agent 组件 / 运维探活用）
- /metrics                Prometheus 指标

鉴权：所有 /agent/* 业务接口要求请求头 X-Internal-Token（app.auth.require_internal）；
健康检查与指标不需要令牌。

链路：每个请求读取 X-Trace-Id（没有则生成）写入 contextvar，日志按同一 ID 与后端 / Worker 串联。

启动 lifespan 里预热 Milvus 集合与 Embedding 模型；任一依赖未就绪只告警，
服务照常起，各接口内部自行降级 —— 与后端「Agent 独立服务可缺席」的设计对称。
"""
import asyncio
import logging
import threading
import time
import uuid
from contextlib import asynccontextmanager

import uvicorn
from fastapi import Depends, FastAPI, Request
from prometheus_fastapi_instrumentator import Instrumentator

from app import extra_tools
from app.auth import require_internal
from app.config import get_settings
from app.logging_setup import get_trace_id, set_trace_id, setup_logging
from app.redis_client import get_agent_redis, get_redis
from app.routes import analyze, chat, vectorize
from app.vector_store import ensure_collections, get_client

settings = get_settings()
setup_logging(settings.log_file_abs, settings.log_level)
logger = logging.getLogger("app.main")

TRACE_HEADER = "X-Trace-Id"


def _warmup_embedding() -> None:
    """后台预热 Embedding 模型。

    模型首次加载约 20~40s。若这发生在首个 /agent/analyze 请求内，请求会长时间阻塞，
    用户看到的是「AI 不可用」的降级文案。这里把它挪到服务启动后的后台线程。
    """
    try:
        from app.llm import embed_text

        started = time.time()
        embed_text("预热")
        logger.info("Embedding 模型预热完成，耗时 %.1fs", time.time() - started)
    except Exception as e:
        logger.warning("Embedding 预热失败（首个请求会再次尝试加载）：%s", e)


@asynccontextmanager
async def lifespan(app: FastAPI):
    """启动时初始化向量集合与模型（幂等、容错），并在后台拉起 Prometheus MCP；关闭时释放。"""
    if ensure_collections():
        logger.info("Milvus 集合就绪")
    else:
        logger.warning("Milvus 暂不可用，向量功能降级；启动 Milvus 后接口会自动重连")

    if settings.embedding_warmup:
        threading.Thread(target=_warmup_embedding, name="embedding-warmup", daemon=True).start()
        logger.info("Embedding 预热任务已提交（后台执行）")

    # MCP 子进程 + 握手要几秒，不能阻塞服务就绪；就绪前对话只是暂时没有监控工具
    mcp_task = asyncio.create_task(extra_tools.start_mcp(), name="mcp-startup")
    try:
        yield
    finally:
        if not mcp_task.done():
            mcp_task.cancel()
        await extra_tools.stop_mcp()


app = FastAPI(
    title="IT运维工单智能Agent", version="1.1.0", lifespan=lifespan,
    docs_url="/docs" if settings.agent_docs else None,
    redoc_url="/redoc" if settings.agent_docs else None,
    openapi_url="/openapi.json" if settings.agent_docs else None,
)

# Prometheus：HTTP 请求计数 / 耗时直方图 / 请求响应大小，默认端点 /metrics
Instrumentator().instrument(app).expose(app, include_in_schema=False)


@app.middleware("http")
async def trace_middleware(request: Request, call_next):
    """读取 / 生成 traceId，写入日志上下文并回写响应头。"""
    incoming = request.headers.get(TRACE_HEADER)
    trace_id = set_trace_id(incoming if incoming else uuid.uuid4().hex)
    response = await call_next(request)
    response.headers[TRACE_HEADER] = trace_id
    return response


# 统一前缀 /agent：后端 AgentClient 请求 /agent/analyze 等路径；全部要求内部令牌
_internal = [Depends(require_internal)]
app.include_router(analyze.router, prefix="/agent", tags=["工单分析"], dependencies=_internal)
app.include_router(chat.router, prefix="/agent", tags=["AI对话"], dependencies=_internal)
app.include_router(vectorize.router, prefix="/agent", tags=["知识向量化"], dependencies=_internal)


@app.get("/")
def health_check():
    """兼容旧探活：服务在跑即 200。"""
    return {"message": "ticket agent is running", "traceId": get_trace_id()}


@app.get("/health")
def health():
    """健康检查：汇总各依赖状态。Redis / Milvus 任一不可用不算致命（接口内部会降级），
    但运维面板应能看到。embedding.loaded 表示模型是否已预热。"""
    # 共享实例与独占实例分开探测：一个不可用不应掩盖另一个的状态
    try:
        redis_ok = bool(get_redis().ping())
    except Exception:
        redis_ok = False
    # 独占实例：对话记忆 / 结果缓存所在；未配置独占实例时与共享实例相同
    try:
        agent_redis_ok = bool(get_agent_redis().ping())
    except Exception:
        agent_redis_ok = False

    milvus_ok = False
    try:
        client = get_client()
        milvus_ok = client is not None and bool(client.has_collection(settings.milvus_knowledge_collection))
    except Exception:
        milvus_ok = False

    embedding_loaded = False
    try:
        from app.llm import _embeddings  # noqa: F401  内部单例，仅用于判断是否已加载
        embedding_loaded = _embeddings is not None
    except Exception:
        embedding_loaded = False

    llm_configured = bool(settings.openai_api_key)
    return {
        "status": "ok",
        "redis": redis_ok,
        "agentRedis": agent_redis_ok,
        "milvus": milvus_ok,
        "embeddingLoaded": embedding_loaded,
        "llmConfigured": llm_configured,
        "internalTokenConfigured": bool(settings.internal_token),
        # 对话 Agent 的外部工具：prometheusMcp 为 ok(n tools) / loading / off / error: ...
        "tools": extra_tools.status(),
    }


if __name__ == "__main__":
    uvicorn.run(
        "app.main:app",
        host=settings.agent_host,
        port=settings.agent_port,
        workers=max(1, settings.agent_workers),
    )
