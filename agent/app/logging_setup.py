"""
日志与 TraceId。

- 后端每个请求带 X-Trace-Id（没有则由本服务生成），写入 contextvar；
- 所有日志记录经 TraceIdFilter 注入 traceId 字段，格式里用 [%(traceId)s] 输出；
- Worker 为每个任务设置 traceId（ai-{ticketId}-{attempt}），与回调后端时的 X-Trace-Id 一致；
- 可选写入滚动文件（logs/agent.log，20MB × 5）。
"""
import contextvars
import logging
import logging.handlers
from pathlib import Path

_trace_id: contextvars.ContextVar[str] = contextvars.ContextVar("trace_id", default="-")


def set_trace_id(value: str | None) -> str:
    tid = (value or "-").strip()[:64] or "-"
    _trace_id.set(tid)
    return tid


def get_trace_id() -> str:
    return _trace_id.get()


class TraceIdFilter(logging.Filter):
    def filter(self, record: logging.LogRecord) -> bool:
        if not hasattr(record, "traceId"):
            record.traceId = get_trace_id()
        return True


def setup_logging(log_file: str = "", level: str = "INFO") -> None:
    """初始化根日志：控制台 + 可选滚动文件；重复调用安全（先移除旧 handler）。"""
    root = logging.getLogger()
    root.setLevel(getattr(logging, level.upper(), logging.INFO))
    for h in list(root.handlers):
        root.removeHandler(h)

    fmt = logging.Formatter(
        "%(asctime)s %(levelname)s %(name)s [%(traceId)s] %(message)s"
    )
    handlers: list[logging.Handler] = [logging.StreamHandler()]
    if log_file:
        Path(log_file).parent.mkdir(parents=True, exist_ok=True)
        handlers.append(logging.handlers.RotatingFileHandler(
            log_file, maxBytes=20 * 1024 * 1024, backupCount=5, encoding="utf-8"))
    for h in handlers:
        h.setFormatter(fmt)
        h.addFilter(TraceIdFilter())
        root.addHandler(h)

    # 第三方库降噪
    for noisy in ("httpx", "httpcore", "urllib3", "pymilvus", "sentence_transformers", "transformers"):
        logging.getLogger(noisy).setLevel(logging.WARNING)
