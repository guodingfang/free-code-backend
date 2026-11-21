"""验证页面根归一：空模板下 page_generate 的根必须是 PageContainer。

判据：
- 顶层 elements 恰好 1 个，type=PageContainer
- 若模型自己出了 Div 根，归一应补出 PageContainer 并留一条 warning
"""

from __future__ import annotations

import json
import os
import urllib.error
import urllib.request

BASE = os.getenv("FREE_AGENT_BASE_URL", "http://127.0.0.1:8080")
USER = os.getenv("FREE_AGENT_TEST_USER", "")
PASSWORD = os.getenv("FREE_AGENT_TEST_PASSWORD", "")
MODULE_ID = os.getenv("FREE_AGENT_TEST_MODULE_ID", "2112373170365976578")
PROMPT = os.getenv(
    "FREE_AGENT_TEST_PROMPT",
    "做一个营收概览页：顶部一个标题和三个指标卡，下面是一个带筛选条件的明细表格。",
)


def call(method: str, path: str, body: dict | None = None, token: str | None = None, timeout: int = 400) -> str:
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read().decode("utf-8", "replace")


def sse_done(raw: str) -> dict:
    for block in raw.replace("\r\n", "\n").split("\n\n"):
        event = None
        data_lines: list[str] = []
        for line in block.split("\n"):
            if line.startswith("event:"):
                event = line[6:].strip()
            elif line.startswith("data:"):
                data_lines.append(line[5:].strip())
        if event == "done" and data_lines:
            try:
                return json.loads("\n".join(data_lines))
            except json.JSONDecodeError:
                continue
    return {}


if not USER or not PASSWORD:
    raise SystemExit("set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD first")

token = json.loads(call("POST", "/api/auth/login", {"username": USER, "password": PASSWORD}))["data"]["token"]

empty = {
    "pageId": "", "pageName": "", "config": {}, "events": [], "apis": {},
    "variables": [], "elements": [], "elementsMap": {}, "dicts": {}, "version": 1,
}
raw = call(
    "POST",
    "/api/ai/chat/stream",
    {
        "scene": "page_generate",
        "message": PROMPT,
        "context": {"pageSchema": empty, "moduleId": MODULE_ID, "locale": "zh-CN"},
    },
    token,
)
done = sse_done(raw)
result = done.get("result") or {}
validation = done.get("validation") or result.get("validation") or {}
schema = result.get("schema") or done.get("schema") or {}
elements = schema.get("elements") or []
warnings = validation.get("warnings") or []
errors = validation.get("errors") or []

print("顶层元素数 :", len(elements))
print("根类型     :", elements[0].get("type") if elements else None)
print("根 id      :", elements[0].get("id") if elements else None)
print("validated  :", done.get("validated", result.get("validated")))
print("errors     :", len(errors), "| warnings:", len(warnings))
for item in errors[:6]:
    message = item.get("message") if isinstance(item, dict) else str(item)
    print("   ERR :", str(message)[:120])
for item in warnings[:6]:
    message = item.get("message") if isinstance(item, dict) else str(item)
    print("   warn:", str(message)[:100])

wrapped = any("已补齐页面根容器" in str(w.get("message") if isinstance(w, dict) else w) for w in warnings)
print()
print("根是 PageContainer:", bool(elements) and elements[0].get("type") == "PageContainer")
print("由归一补齐的      :", wrapped)
