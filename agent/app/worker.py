"""
AI 分析任务消费者（Redis Stream）。

启动方式（项目根目录）：
    .\\.venv\\Scripts\\python.exe -m app.worker

流程：
1. 确保消费组存在（ai-workers）；
2. 定期（默认 30s）XAUTOCLAIM 回收崩溃消费者遗留的待确认消息；
3. XREADGROUP 读取新任务 → 回调后端置 RUNNING → run_agent → 回调 DONE；
4. 执行失败回调 RETRY：重试计数（ai_attempt）与重新投递全部由后端编排，
   Worker 不再自行 xadd 新消息，避免两套 attempt 互相不同步；
5. 最终回调（DONE / RETRY）失败时不 XACK，保留在 Pending List，
   由 XAUTOCLAIM 接管；后端 AnalyzeRecoveryJob 只负责把超时 RUNNING 退回 QUEUED。

鉴权：回调后端 /internal/** 携带 X-Internal-Token（与后端 app.internal-token 一致）。

注意：处理成功/失败后都要 XACK，避免消息永远停留在 Pending List；
处理中崩溃则不 XACK，由 XAUTOCLAIM 在 idle 超时后接管（至少一次语义），
后端回调使用状态条件更新，因此重复执行不会产生重复写入。

指标：独立进程没有 FastAPI，用 prometheus_client 在 metrics_port（默认 8001）暴露 /metrics：
- ai_tasks_total{status}            任务处理计数
- ai_task_duration_seconds          任务耗时直方图
"""
import logging
import os
import threading
import time

import requests
from prometheus_client import Counter, Histogram, start_http_server

from app.agent import run_agent
from app.config import get_settings
from app.logging_setup import get_trace_id, set_trace_id, setup_logging
from app.redis_client import get_redis

settings = get_settings()
setup_logging(settings.log_file_abs, settings.log_level)
logger = logging.getLogger("app.worker")

_session = requests.Session()

TASKS = Counter("ai_tasks_total", "AI 分析任务处理结果", ["status"])
DURATION = Histogram("ai_task_duration_seconds", "AI 分析任务耗时（秒）",
                     buckets=(1, 2, 5, 10, 20, 30, 60, 120))


def _safe_error(e: BaseException) -> str:
    """把内部异常折叠成可以安全展示给终端用户的文案。

    为什么不能直接用 str(e)：Worker 的异常来自 LLM 客户端 / Milvus / HTTP 调用，
    原文常含 URL、主机名、端口甚至密钥片段；而这个字符串会经 /internal/ticket/{id}/ai-result
    落到 ticket.ai_error，再由详情页原样展示给提交人。
    因此这里只给固定文案，完整堆栈进日志（调用方已 logger.exception）。
    """
    name = type(e).__name__.lower()
    if isinstance(e, TimeoutError) or "timeout" in name:
        return "AI 分析超时，请稍后重新分析"
    if isinstance(e, (ConnectionError, OSError)) or "connection" in name:
        return "AI 依赖服务连接失败，请稍后重新分析"
    if "ratelimit" in name or "429" in str(e)[:32]:
        return "AI 服务繁忙，请稍后重新分析"
    if "auth" in name or "permission" in name:
        return "AI 服务鉴权失败，请联系管理员"
    return "AI 分析失败，请稍后重新分析"


def _report(ticket_id: int, payload: dict) -> bool:
    """回调后端内部接口（X-Internal-Token）；失败只记日志，返回 False。"""
    try:
        resp = _session.post(
            f"{settings.backend_base_url}/internal/ticket/{ticket_id}/ai-result",
            json=payload,
            headers={
                "X-Internal-Token": settings.internal_token,
                "X-Trace-Id": get_trace_id(),
                "Content-Type": "application/json;charset=UTF-8",
            },
            timeout=settings.backend_timeout,
        )
        if resp.status_code != 200:
            logger.warning("回调后端非 200 ticket=%s status=%s http=%s body=%s",
                           ticket_id, payload.get("status"), resp.status_code, resp.text[:200])
            return False
        return True
    except Exception as e:
        logger.warning("回调后端失败 ticket=%s status=%s：%s", ticket_id, payload.get("status"), e)
        return False


def _ensure_group(client, stream: str, group: str) -> None:
    try:
        client.xgroup_create(stream, group, id="0", mkstream=True)
        logger.info("已创建消费组 %s/%s", stream, group)
    except Exception as e:
        if "BUSYGROUP" not in str(e):
            logger.warning("创建消费组失败（可能已存在）：%s", e)


def _handle(client, message_id: str, fields: dict) -> None:
    stream = settings.analyze_stream
    group = settings.analyze_group
    try:
        ticket_id = int(fields.get("ticketId"))
        attempt = int(fields.get("attempt", 0))
    except Exception:
        logger.error("非法任务消息 id=%s fields=%s，丢弃", message_id, fields)
        client.xack(stream, group, message_id)
        return

    set_trace_id(f"ai-{ticket_id}-{attempt}")
    started = time.time()
    final_reported = False
    _report(ticket_id, {"status": "RUNNING", "attempt": attempt})
    try:
        result = run_agent(ticket_id, fields.get("title", ""), fields.get("description", ""),
                           fields.get("faultType") or None)
        final_reported = _report(ticket_id, {
            "status": "DONE",
            "faultType": result.get("faultType"),
            "suggestion": result.get("suggestion"),
            "similar": result.get("similar"),
            "attempt": attempt,
        })
        TASKS.labels("DONE").inc()
        logger.info("工单 %s 分析完成（attempt=%s，%.1fs）", ticket_id, attempt, time.time() - started)
    except Exception as e:
        logger.exception("工单 %s 分析失败", ticket_id)
        TASKS.labels("RETRY").inc()
        # 交由后端决定：未达上限则重新投递（attempt+1），达到上限置 FAILED。
        # error 只给用户可读的安全文案，异常原文留在上面的日志里。
        final_reported = _report(ticket_id, {"status": "RETRY", "error": _safe_error(e), "attempt": attempt})
    finally:
        DURATION.observe(time.time() - started)
        try:
            if (final_reported):
                client.xack(stream, group, message_id)
            else:
                # 最终回调失败时保留 Pending 消息，交给 XAUTOCLAIM 重试；
                # 提前 XACK 会让补偿任务永远等不到一条可接管的消息。
                logger.warning("工单 %s 最终回调失败，保留消息等待接管 id=%s", ticket_id, message_id)
        finally:
            set_trace_id(None)


def _consume_claimed(client, consumer: str) -> int:
    """回收崩溃消费者遗留的消息（至少一次投递）。"""
    try:
        result = client.xautoclaim(
            name=settings.analyze_stream,
            groupname=settings.analyze_group,
            consumername=consumer,
            min_idle_time=settings.analyze_claim_idle_ms,
            start_id="0-0",
            count=10,
        )
    except Exception as e:
        logger.debug("XAUTOCLAIM 失败：%s", e)
        return 0
    messages = result[1] if isinstance(result, (list, tuple)) and len(result) > 1 else []
    for message_id, fields in messages or []:
        logger.info("接管超时任务 id=%s", message_id)
        _handle(client, message_id, fields)
    return len(messages or [])


def _warmup() -> None:
    """消费前先加载 embedding 模型。

    Worker 与 API 是两个进程，各自持有模型；若不预热，
    队列里的第一个任务会额外承担 10 秒左右的模型加载时间。
    """
    try:
        from app.llm import embed_text
        started = time.time()
        embed_text("预热")
        logger.info("Worker Embedding 预热完成，耗时 %.1fs", time.time() - started)
    except Exception as e:
        logger.warning("Worker Embedding 预热失败（首个任务会重试加载）：%s", e)


def _start_metrics() -> None:
    """在独立端口暴露 /metrics 供 Prometheus 抓取；失败不影响消费。"""
    try:
        start_http_server(settings.metrics_port)
        logger.info("Worker 指标已暴露在 :%s/metrics", settings.metrics_port)
    except Exception as e:
        logger.warning("Worker 指标端口启动失败（不影响消费）：%s", e)


def main() -> None:
    logger.info("AI Worker 启动：stream=%s group=%s", settings.analyze_stream, settings.analyze_group)
    threading.Thread(target=_start_metrics, name="metrics", daemon=True).start()
    _warmup()

    last_claim = 0.0
    claim_interval = max(1, settings.analyze_claim_interval_ms / 1000.0)
    while True:
        client = get_redis()
        if client is None:
            logger.warning("Redis 未就绪，5 秒后重试")
            time.sleep(5)
            continue

        consumer = f"worker-{os.getpid()}"
        _ensure_group(client, settings.analyze_stream, settings.analyze_group)

        try:
            # 首轮立即回收一次，之后按间隔执行，减少对 Redis 的空转压力
            now = time.time()
            if now - last_claim >= claim_interval:
                _consume_claimed(client, consumer)
                last_claim = now
            # block 必须小于 Redis socket_timeout（2s），否则阻塞读会被客户端判定为超时
            response = client.xreadgroup(
                settings.analyze_group, consumer,
                {settings.analyze_stream: ">"},
                count=1,
                block=1000,
            )
            if not response:
                continue
            for _, messages in response:
                for message_id, fields in messages:
                    _handle(client, message_id, fields)
        except KeyboardInterrupt:
            logger.info("Worker 收到停止信号，退出")
            return
        except Exception as e:
            logger.warning("消费循环异常，2 秒后重试：%s", e)
            time.sleep(2)


if __name__ == "__main__":
    main()
