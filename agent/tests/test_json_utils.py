"""
LLM JSON 解析容错测试：python -m pytest tests -q
"""
from app.json_utils import parse_llm_json


def test_plain_json():
    assert parse_llm_json('{"fault_type": "network", "suggestion": "ok"}') == {
        "fault_type": "network", "suggestion": "ok"}


def test_markdown_fence_with_language():
    text = '```json\n{"fault_type": "hardware", "suggestion": "x"}\n```'
    assert parse_llm_json(text)["fault_type"] == "hardware"


def test_markdown_fence_without_language():
    text = '```\n{"fault_type": "software"}\n```'
    assert parse_llm_json(text)["fault_type"] == "software"


def test_prefix_and_suffix_text():
    text = '好的，分析结果如下：\n{"fault_type": "account", "suggestion": "y"}\n以上供参考。'
    assert parse_llm_json(text)["fault_type"] == "account"


def test_invalid_returns_none():
    assert parse_llm_json("not json at all") is None
    assert parse_llm_json("") is None
    assert parse_llm_json(None) is None
    assert parse_llm_json("[1, 2, 3]") is None
