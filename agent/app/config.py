"""
全局配置模块。

用 pydantic-settings 的 BaseSettings 从项目根目录 .env 读取配置：
- 字段名与 .env 里的键自动对应（大小写不敏感），如 OPENAI_API_KEY -> openai_api_key
- SettingsConfigDict(env_file=".env") 指定配置文件；这里用绝对路径，
  保证无论从哪个目录启动服务都能读到
- extra="ignore"：.env 里多写的键不报错，方便以后扩展
"""
from functools import lru_cache
from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict

# 项目根目录（app/config.py 往上两级），用于解析 .env / 模型等相对路径
BASE_DIR = Path(__file__).resolve().parent.parent


class Settings(BaseSettings):
    """服务全部可配置项，默认值即本机演示环境的约定值。"""

    model_config = SettingsConfigDict(
        env_file=str(BASE_DIR / ".env"),
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # ---------- 服务监听 ----------
    # 监听地址：后端在本机直连 /agent/*，Nginx 也不暴露 /agent，因此默认只绑回环地址。
    # 确有容器内访问需求（如把 Agent 放进 Docker）时才改成 0.0.0.0，并确保内部令牌足够强。
    agent_host: str = "127.0.0.1"
    agent_port: int = 8000
    agent_workers: int = 1  # uvicorn 进程数；每个进程各加载一份 Embedding 模型
    # 同一进程内并发编码上限（CPU 推理受 GIL 限制，并发多了只会互相拖慢）
    embedding_max_concurrency: int = 2
    # 是否开放 /docs /redoc /openapi.json（开发期开着方便调试，生产建议关闭）
    agent_docs: bool = True

    # ---------- 服务间鉴权 ----------
    # 后端 → Agent 的 X-Internal-Token；Agent Worker → 后端 /internal/** 也带同一个头
    # 必须与后端 application.yml 的 app.internal-token 一致
    internal_token: str = ""

    # ---------- 日志 ----------
    log_file: str = "logs/agent.log"  # 空 = 仅控制台
    log_level: str = "INFO"

    # ---------- LLM（OpenAI 兼容协议） ----------
    openai_api_key: str = ""
    openai_api_base: str = "https://api.deepseek.com"
    llm_model: str = "deepseek-chat"
    llm_temperature: float = 0.2
    # 超时预算：timeout × (max_retries + 1) + 检索 必须 < 后端 RestTemplate 读超时（60s）< 前端超时（90s）
    # 25 × 2 + 检索 ≈ 55s 以内；不要改成 ≥ 60，否则后端先超时，拿不到这里的规则兜底结果
    llm_timeout: int = 25
    llm_max_retries: int = 1
    # 对话 Agent 最大推理步数（每一步可能调用一次工具 = 一次后端请求）
    chat_max_steps: int = 6

    # ---------- Embedding ----------
    embedding_model_path: str = "app/models/all-MiniLM-L6-v2"
    embedding_device: str = "cpu"
    embedding_dim: int = 384  # all-MiniLM-L6-v2 输出维度，建 Milvus 集合时用
    hf_endpoint: str = "https://hf-mirror.com"
    embedding_warmup: bool = True  # 启动后台预热，避免首个请求承担模型加载时间

    # ---------- Milvus ----------
    milvus_uri: str = "http://localhost:19530"
    milvus_knowledge_collection: str = "knowledge"
    milvus_ticket_collection: str = "tickets"
    milvus_timeout: int = 10  # 单次检索/写入超时（秒），防止 Milvus 假死挂住线程

    # ---------- Redis（缓存 + 任务队列） ----------
    # 本机 6379 被 Redis 3.2 占用（不支持 Stream），项目专用实例在 6380
    # redis_url：与后端共享的实例，Agent 只用它消费任务 Stream（生产者是后端）
    redis_url: str = "redis://127.0.0.1:6380/0"
    # agent_redis_url：Agent 独占实例（6381，noeviction），存放对话记忆与结果缓存；
    # 为空时回落到 redis_url（老环境 / 单实例部署不受影响）
    agent_redis_url: str = ""
    analysis_cache_ttl: int = 3600  # AI 分析结果缓存（秒）
    rag_cache_ttl: int = 600        # RAG 检索结果缓存（秒）
    # 对话记忆：每个会话保留最近 N 轮（1 轮 = 用户一句 + AI 一句），超过后裁掉最早的
    chat_history_rounds: int = 10
    # 每个用户最多保留 N 个会话（含历史记录），新建第 N+1 个时最早的那个被删除
    chat_max_sessions: int = 5
    # 会话记忆保留时长（秒），每次对话续期；到期自然过期，不依赖淘汰策略（默认 7 天）
    chat_session_ttl: int = 7 * 24 * 3600
    # 提示词版本：改动系统提示词后递增，使旧缓存自然失效
    prompt_version: str = "v1"
    # 队列消费与重试
    analyze_stream: str = "ticket:analyze"
    analyze_group: str = "ai-workers"
    # 处理中消息超过该时长未被 ack 才允许被其他消费者接管；需大于单任务最坏耗时（≈55s）
    analyze_claim_idle_ms: int = 240000
    # 每隔多久执行一次 XAUTOCLAIM（毫秒），不必每轮都扫
    analyze_claim_interval_ms: int = 30000

    # ---------- 反向调用 SpringBoot ----------
    backend_base_url: str = "http://localhost:8080/api"
    backend_timeout: int = 15

    # ---------- 对话 Agent 的外部工具（都可独立关闭；任一不可用不影响原有工单工具） ----------
    # 1) Prometheus（MCP，只读）：经 langchain-mcp-adapters 以 stdio 拉起 prometheus-mcp-server。
    #    server 跑在 uvx 的隔离环境里（它依赖 starlette 1.x，装进本项目 venv 会和 FastAPI 0.115 冲突），
    #    因此本机需要 uv（https://docs.astral.sh/uv/）；没有的话把 mcp_prometheus_enabled 设为 false，
    #    或把 prometheus_mcp_command 指向任意能启动该 server 的命令（如 docker run ...）。
    mcp_prometheus_enabled: bool = True
    prometheus_url: str = "http://127.0.0.1:9090"
    prometheus_mcp_command: str = "uvx"
    prometheus_mcp_args: str = "--from prometheus-mcp-server prometheus-mcp-server"
    # 只暴露给模型的工具（逗号分隔，取 server 原名）；工具总数要控制，模型才选得准
    prometheus_mcp_tools: str = "execute_query,execute_range_query,list_metrics,get_metric_metadata,get_targets"
    mcp_read_timeout: int = 30  # 单次 MCP 调用读超时（秒）
    # 2) MySQL 只读查询（原生工具 + pymysql）：必须使用只有 SELECT 权限的专用账号，不要填 root
    mysql_ro_enabled: bool = True
    mysql_ro_host: str = "127.0.0.1"
    mysql_ro_port: int = 3306
    mysql_ro_user: str = "ticket_ro"
    mysql_ro_password: str = ""
    mysql_ro_db: str = "ticket_agent"
    mysql_ro_max_rows: int = 200       # 单次最多返回行数（没写 LIMIT 的 SELECT 会自动补上）
    mysql_ro_query_timeout: int = 10   # 单条 SQL 执行超时（秒）
    # 3) 联网搜索 / 读网页：DeepSeek Search & Fetch API，与 LLM 共用 OPENAI_API_KEY，按成功请求计费
    web_search_enabled: bool = True
    web_search_api_base: str = "https://api.deepseek.com"
    web_search_max_results: int = 5
    web_search_hourly_limit: int = 60  # 本进程每小时最多搜索次数（防止模型失控刷接口）
    web_fetch_hourly_limit: int = 60   # 本进程每小时最多读网页次数（此前完全没有限额）
    web_fetch_max_chars: int = 6000    # 读网页时返回给模型的正文上限（字符）

    # ---------- 指标 ----------
    metrics_port: int = 8001  # Worker 独立进程没有 FastAPI，用这个端口暴露 /metrics

    @property
    def embedding_model_abs(self) -> str:
        """把模型相对路径解析成绝对路径（相对于项目根）。"""
        p = Path(self.embedding_model_path)
        return str(p if p.is_absolute() else BASE_DIR / p)

    @property
    def log_file_abs(self) -> str:
        """日志文件绝对路径（相对于项目根）；空串表示不写文件。"""
        if not self.log_file:
            return ""
        p = Path(self.log_file)
        return str(p if p.is_absolute() else BASE_DIR / p)


@lru_cache
def get_settings() -> Settings:
    """单例：整个进程只读一次 .env。"""
    return Settings()
