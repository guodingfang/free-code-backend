"""线上验收：会话消息里的参考图元数据能否在刷新后恢复。

用一张真实存在的历史图片 id（用户自己的），把它挂到新会话的一轮 run 上，
然后读会话详情，检查 messages[].images 的字段是否齐全。
"""

from __future__ import annotations

import json
import os
import sys
import urllib.error
import urllib.request

BASE = os.getenv("FREE_AGENT_BASE_URL", "http://127.0.0.1:8080")
USER = os.getenv("FREE_AGENT_TEST_USER", "")
PASSWORD = os.getenv("FREE_AGENT_TEST_PASSWORD", "")
IMAGE_ID = os.getenv("FREE_AGENT_TEST_IMAGE_ID", "")
# 用查询类目标：消息里照常记图片快照，但几秒就返回，不会撞上网关超时。
GOAL = os.getenv("FREE_AGENT_TEST_IMAGE_GOAL", "系统里有哪些组件")


def call(
    method: str, path: str, body: dict | None = None, token: str | None = None,
    timeout: int = 300,
) -> dict:
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as exc:
        return json.loads(exc.read().decode("utf-8", "replace"))


if not USER or not PASSWORD:
    raise SystemExit("set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD first")

token = call("POST", "/api/auth/login", {"username": USER, "password": PASSWORD})["data"]["token"]

if not IMAGE_ID:
    print("set FREE_AGENT_TEST_IMAGE_ID (a live image id of this user) to run this check")
    raise SystemExit(2)

detail = call("GET", f"/api/ai/images/detail?id={IMAGE_ID}", None, token)
print("free-ai 图片元数据:", json.dumps(detail.get("data"), ensure_ascii=False))
if detail.get("code") != 0:
    raise SystemExit("image id 不可用，换一个")

conversation = call("POST", "/api/agent/conversations", {"title": "图片快照验收"}, token)["data"]
cid = conversation["id"]
print("会话:", cid)

try:
    run = call(
        "POST",
        "/api/agent/runs",
        {"goal": GOAL, "conversationId": cid, "imageIds": [IMAGE_ID]},
        token,
    )["data"]
    print("run:", run["status"], "| image_ids:", run.get("image_ids"))

    fetched = call("GET", f"/api/agent/conversations/{cid}", None, token)["data"]
    user_message = next(m for m in fetched["messages"] if m["role"] == "user")
    print()
    print("=== messages[] 里的图片字段 ===")
    print(json.dumps(user_message.get("images"), ensure_ascii=False, indent=2))

    checks = [
        ("messages[].images 非空", bool(user_message.get("images"))),
        ("imageId 存在", bool((user_message.get("images") or [{}])[0].get("imageId"))),
        ("filename 存在", bool((user_message.get("images") or [{}])[0].get("filename"))),
        ("width/height 存在", bool((user_message.get("images") or [{}])[0].get("width"))),
        ("expiresAt 存在", bool((user_message.get("images") or [{}])[0].get("expiresAt"))),
        ("image_ids 仍保留（内部去重用）", user_message.get("image_ids") == [IMAGE_ID]),
        ("run 上也有 image_ids", run.get("image_ids") == [IMAGE_ID]),
        ("消息自身字段仍 snake_case", "conversation_id" in user_message),
    ]
    print()
    failed = 0
    for label, ok in checks:
        print(f"  [{'PASS' if ok else 'FAIL'}] {label}")
        if not ok:
            failed += 1
    print()
    print("结果:", "ALL PASS" if failed == 0 else f"{failed} 项失败")
    sys.exit(1 if failed else 0)
finally:
    call("POST", "/api/agent/conversations/delete", {"id": cid}, token)
