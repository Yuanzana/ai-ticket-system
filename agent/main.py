"""
服务启动入口：在项目根目录执行  python main.py
（或 uvicorn app.main:app --host 0.0.0.0 --port 8000）

FastAPI 应用本体在 app/main.py，这里只负责拉起 uvicorn。
监听地址 / 端口 / 进程数取自 .env（AGENT_HOST / AGENT_PORT / AGENT_WORKERS）。
"""
from app.config import get_settings
from app.main import app  # noqa: F401  保证直接 python main.py 时应用可被导入

if __name__ == "__main__":
    import uvicorn

    s = get_settings()
    uvicorn.run("app.main:app", host=s.agent_host, port=s.agent_port, workers=max(1, s.agent_workers))
