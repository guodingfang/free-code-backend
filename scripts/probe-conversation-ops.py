"""Read-only probe: which conversation management operations exist today.

Only lists and probes route existence; no data is created, renamed, or deleted.
"""

from __future__ import annotations

import json
import os
import urllib.error
import urllib.request

BASE = os.getenv("FREE_AGENT_BASE_URL", "http://127.0.0.1:8080")
USER = os.getenv("FREE_AGENT_TEST_USER", "")
PASSWORD = os.getenv("FREE_AGENT_TEST_PASSWORD", "")


def call(method: str, path: str, body: dict | None = None, token: str | None = None) -> tuple[int, str]:
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.status, resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read().decode("utf-8", "replace")


if not USER or not PASSWORD:
    raise SystemExit("set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD first")

status, body = call("POST", "/api/auth/login", {"username": USER, "password": PASSWORD})
token = json.loads(body)["data"]["token"] if status == 200 else ""
print("login:", status)
print()

probes = [
    # Agent 会话（Python）
    ("POST", "/api/agent/conversations/list", {"page": 1, "pageSize": 1}),
    ("POST", "/api/agent/conversations/rename", {"id": "__probe_none__", "title": "x"}),
    ("POST", "/api/agent/conversations/delete", {"id": "__probe_none__"}),
    ("POST", "/api/agent/conversations/archive", {"id": "__probe_none__"}),
    ("POST", "/api/agent/conversations/group", {"id": "__probe_none__"}),
    # 原 AI 会话（Java free-ai）
    ("POST", "/api/ai/conversations/list", {"page": 1, "pageSize": 1}),
    ("POST", "/api/ai/conversations/rename", {"id": "__probe_none__", "title": "x"}),
    ("POST", "/api/ai/conversations/delete", {"id": "__probe_none__"}),
    ("POST", "/api/ai/conversations/archive", {"id": "__probe_none__"}),
]

print(f"{'method':6} {'path':42} {'status':6} body")
print("-" * 100)
for method, path, body in probes:
    code, text = call(method, path, body, token)
    print(f"{method:6} {path:42} {code:<6} {text[:70]}")
