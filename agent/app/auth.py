"""
服务间鉴权：所有 /agent/* 业务接口只接受携带正确 X-Internal-Token 的请求。

为什么必须做：Agent 内部的工具回调持有访问后端的凭据，对话接口还接受自由文本；
若端口对局域网开放且无鉴权，任何人都能借 Agent 之手调用后端。
健康检查（/、/health）与指标（/metrics）不需要令牌，供探活与 Prometheus 抓取。
"""
import hmac

from fastapi import Header, HTTPException

from app.config import get_settings


async def require_internal(
        x_internal_token: str | None = Header(default=None, alias="X-Internal-Token")) -> None:
    expected = get_settings().internal_token
    if not expected:
        # 未配置则拒绝一切业务请求：宁可不可用，不可裸奔
        raise HTTPException(status_code=503, detail="INTERNAL_TOKEN 未配置，Agent 拒绝提供服务")
    if not x_internal_token or not hmac.compare_digest(x_internal_token, expected):
        raise HTTPException(status_code=401, detail="invalid internal token")
