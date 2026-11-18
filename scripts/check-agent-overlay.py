"""Check whether an Agent modify/generate turn preserves page overlays.

The model regenerates the whole schema, so overlays (which it was never asked to
touch) are the field most likely to vanish. This measures it instead of guessing.
"""

from __future__ import annotations

import json
import os
import time
import urllib.request

BASE = os.getenv("FREE_AGENT_BASE_URL", "http://127.0.0.1:8080")
USER = os.getenv("FREE_AGENT_TEST_USER", "")
PASSWORD = os.getenv("FREE_AGENT_TEST_PASSWORD", "")

OVERLAY = {
    "id": "overlay_keep_me",
    "kind": "modal",
    "name": "保留验证",
    "title": "保留验证",
    "visibleVar": "overlay_keep_visible",
    "zIndex": 2100,
    "width": "640px",
    "elements": [{"id": "form_keep", "type": "Form", "name": "表单"}],
    "elementsMap": {
        "form_keep": {
            "id": "form_keep",
            "type": "Form",
            "name": "表单",
            "config": {"props": {}, "style": {}, "events": [], "api": {}},
        }
    },
    "config": {"events": [], "showFooter": True},
}


def post(path: str, body: dict, token: str | None = None, timeout: int = 60) -> dict:
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(
        BASE + path, data=json.dumps(body).encode(), headers=headers, method="POST"
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode())


def get(path: str, token: str) -> dict:
    req = urllib.request.Request(BASE + path, headers={"Authorization": f"Bearer {token}"})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.loads(resp.read().decode())


def stream(body: dict, token: str, timeout: int = 600) -> dict:
    req = urllib.request.Request(
        BASE + "/api/agent/stream",
        data=json.dumps(body).encode(),
        headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8", "replace")
    run: dict = {}
    for block in raw.replace("\r\n", "\n").split("\n\n"):
        name = None
        data: list[str] = []
        for line in block.split("\n"):
            if line.startswith("event:"):
                name = line[6:].strip()
            elif line.startswith("data:"):
                data.append(line[5:].strip())
        if name in ("run.completed", "run.failed") and data:
            run = (json.loads("\n".join(data)) or {}).get("data") or {}
    return run


if not USER or not PASSWORD:
    raise SystemExit("set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD first")

token = post("/api/auth/login", {"username": USER, "password": PASSWORD})["data"]["token"]
name = f"Agent弹框保留验证-{int(time.time())}"
page_id = post("/api/pages/create", {"name": name}, token)["data"]["id"]
print("page:", page_id)

try:
    schema = {
        "pageName": name,
        "config": {"props": {}, "style": {}},
        "events": [],
        "apis": {},
        "variables": [
            {
                "name": "overlay_keep_visible",
                "defaultValue": False,
                "type": "boolean",
                "description": "弹框可见变量",
            }
        ],
        "dicts": [],
        "elements": [
            {
                "id": "el_page",
                "type": "PageContainer",
                "name": "页面",
                "config": {"props": {}},
                "elements": [
                    {
                        "id": "el_title",
                        "type": "Title",
                        "name": "标题",
                        "config": {"props": {"text": "旧标题", "level": 1}},
                    }
                ],
            }
        ],
        "elementsMap": {},
        "overlays": [OVERLAY],
    }
    post("/api/pages/update", {"id": page_id, "schema": schema}, token)
    before_detail = get(f"/api/pages/detail?id={page_id}", token)["data"]
    before = before_detail.get("schema") or before_detail
    print("保存后 overlays:", len(before.get("overlays") or []))

    run = stream(
        {"goal": "把页面标题改成新标题", "pageId": page_id, "mode": "modify"}, token
    )
    agent = (run.get("result") or {}).get("agent") or {}
    artifacts = agent.get("artifacts") or {}
    produced = artifacts.get("schema") or {}
    print("agent status :", run.get("status"), "| kind:", agent.get("kind"))
    print("产出 overlays:", len(produced.get("overlays") or []) if isinstance(produced, dict) else "n/a")

    # 应用到工作副本，看落库后是否还在
    if isinstance(produced, dict) and produced.get("elements"):
        merged = dict(produced)
        post("/api/pages/update", {"id": page_id, "schema": merged}, token)
    after_detail = get(f"/api/pages/detail?id={page_id}", token)["data"]
    after = after_detail.get("schema") or after_detail
    after_overlays = after.get("overlays") or []
    print("应用后 overlays:", len(after_overlays))
    kept = any(o.get("id") == "overlay_keep_me" for o in after_overlays if isinstance(o, dict))
    print()
    print("RESULT:", "Agent 保留了弹框层" if kept else "Agent 丢失了弹框层（需要后端合并兜底）")
finally:
    post("/api/pages/delete", {"id": page_id}, token)
