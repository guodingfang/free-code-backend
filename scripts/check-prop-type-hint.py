"""端到端验收：类型提示注入后，PROP_TYPE 类告警是否下降。

跑一次 page_generate，打印校验告警的码分布，重点看 PROP_TYPE。
用来对比「注入前 / 注入后」，判据是告警里还有没有 labelWidth / level / wrap 这类
「期望 string 实际数字/布尔」的条目。
"""

from __future__ import annotations

import json
import os
import urllib.error
import urllib.request
from collections import Counter

BASE = os.getenv("FREE_AGENT_BASE_URL", "http://127.0.0.1:8080")
USER = os.getenv("FREE_AGENT_TEST_USER", "")
PASSWORD = os.getenv("FREE_AGENT_TEST_PASSWORD", "")
MODULE_ID = os.getenv("FREE_AGENT_TEST_MODULE_ID", "2112373170365976578")
PROMPT = os.getenv(
    "FREE_AGENT_TEST_PROMPT",
    "做一个营收概览页：顶部有一个标题和三个指标卡，下面是一个带筛选条件的明细表格。",
)


def call(method: str, path: str, body: dict | None = None, token: str | None = None, timeout: int = 300):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.read().decode("utf-8", "replace"), resp.headers.get("content-type", "")
    except urllib.error.HTTPError as exc:
        return exc.read().decode("utf-8", "replace"), ""


if not USER or not PASSWORD:
    raise SystemExit("set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD first")

raw, _ = call("POST", "/api/auth/login", {"username": USER, "password": PASSWORD})
token = json.loads(raw)["data"]["token"]

empty_schema = {
    "pageName": "验收页",
    "elements": [
        {
            "id": "el_page",
            "type": "PageContainer",
            "config": {"props": {}},
            "elements": [],
        }
    ],
    "elementsMap": {},
    "apis": {},
    "variables": [],
    "dicts": {},
}

raw, content_type = call(
    "POST",
    "/api/ai/chat/stream",
    {
        "scene": "page_generate",
        "message": PROMPT,
        "context": {"pageSchema": empty_schema, "moduleId": MODULE_ID, "locale": "zh-CN"},
    },
    token,
)
print("content-type:", content_type)

done = None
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
            done = json.loads("\n".join(data_lines))
        except json.JSONDecodeError:
            pass

if not done:
    print("没有收到 done 事件，原始片段：")
    print(raw[:600])
    raise SystemExit(1)

result = done.get("result") or {}
validation = done.get("validation") or result.get("validation") or {}
warnings = validation.get("warnings") or []
errors = validation.get("errors") or []

print()
print("validated:", done.get("validated") or result.get("validated"),
      "| repairRounds:", done.get("repairRounds") or result.get("repairRounds"))
print("errors:", len(errors), "| warnings:", len(warnings))
print("警告码分布:", dict(Counter(w.get("code") for w in warnings if isinstance(w, dict))))

prop_type = [w for w in warnings if isinstance(w, dict) and w.get("code") == "PROP_TYPE"]
print()
print(f"PROP_TYPE 条数：{len(prop_type)}")
for item in prop_type[:10]:
    print("  ", item.get("message"))
print()
print("判据：PROP_TYPE 为 0（或只剩 enum 类属性如 Flex.wrap）说明类型提示生效")
