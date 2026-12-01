"""
LLM 输出解析的小工具（无重依赖，便于单元测试）。

LLM 即便被要求「只输出 JSON」，也常会包一层 ```json 围栏、加一句开场白或结尾解释。
直接 json.loads 失败就丢弃整段结果，会让分析质量从「LLM 结果」断崖式掉到「关键词规则」，
所以这里做容错提取：剥围栏 → 取第一个 '{' 到最后一个 '}' → 解析 → 校验类型。
"""
import json


def parse_llm_json(text: str) -> dict | None:
    """从 LLM 原始输出中尽力提取一个 JSON 对象；无法提取返回 None。"""
    if text is None:
        return None
    s = str(text).strip()
    if not s:
        return None

    # 1) 直接解析（最常见：response_format=json_object 已保证纯 JSON）
    try:
        data = json.loads(s)
        return data if isinstance(data, dict) else None
    except Exception:
        pass

    # 2) 剥掉 markdown 代码围栏：```json ... ``` 或 ``` ... ```
    if "```" in s:
        parts = s.split("```")
        for part in parts:
            body = part.strip()
            if body.lower().startswith("json"):
                body = body[4:].strip()
            if body.startswith("{"):
                s = body
                break

    # 3) 取第一个 '{' 到最后一个 '}'（容忍前后缀解释文字）
    start, end = s.find("{"), s.rfind("}")
    if start == -1 or end == -1 or end <= start:
        return None
    try:
        data = json.loads(s[start:end + 1])
        return data if isinstance(data, dict) else None
    except Exception:
        return None
