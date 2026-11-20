"""会话管理的线上验收：重命名 / 归档 / 软删 / 分组。

会真实创建会话与分组，结束时清理（软删 + 删分组），不碰他人的数据。
凭据从环境变量读：FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD。
"""

from __future__ import annotations

import json
import os
import urllib.error
import urllib.request

BASE = os.getenv("FREE_AGENT_BASE_URL", "http://127.0.0.1:8080")
USER = os.getenv("FREE_AGENT_TEST_USER", "")
PASSWORD = os.getenv("FREE_AGENT_TEST_PASSWORD", "")

passed: list[str] = []
failed: list[str] = []


def call(method: str, path: str, body: dict | None = None, token: str | None = None) -> dict:
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", "replace")
        try:
            return json.loads(raw)
        except json.JSONDecodeError:
            return {"code": -1, "message": raw, "data": None}


def check(label: str, ok: bool, detail: str = "") -> None:
    (passed if ok else failed).append(label)
    print(f"  [{'PASS' if ok else 'FAIL'}] {label}{(' — ' + detail) if detail and not ok else ''}")


if not USER or not PASSWORD:
    raise SystemExit("set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD first")

login = call("POST", "/api/auth/login", {"username": USER, "password": PASSWORD})
token = login["data"]["token"]
print("login ok")
print()

# ---- 重命名 ----
conv = call("POST", "/api/agent/conversations", {"title": "验收-原名"}, token)["data"]
cid = conv["id"]
updated_at_before = conv["updated_at"]

renamed = call("POST", "/api/agent/conversations/rename", {"id": cid, "title": "验收-改名后"}, token)
check("rename 返回新标题", renamed.get("code") == 0 and renamed["data"]["title"] == "验收-改名后", str(renamed))
check("rename 不改 updated_at", renamed["data"]["updated_at"] == updated_at_before, renamed["data"]["updated_at"])

empty = call("POST", "/api/agent/conversations/rename", {"id": cid, "title": ""}, token)
check("rename 空标题 → 1001", empty.get("code") == 1001, str(empty.get("code")))

missing = call("POST", "/api/agent/conversations/rename", {"id": "no-such-id", "title": "x"}, token)
check("rename 不存在 → 1100", missing.get("code") == 1100, str(missing.get("code")))

# ---- 归档 ----
archived = call("POST", "/api/agent/conversations/archive", {"id": cid, "archived": True}, token)
check("archive 置位", archived.get("code") == 0 and archived["data"]["archived"] is True, str(archived))

rows = call("POST", "/api/agent/conversations/list", {"page": 1, "pageSize": 100}, token)["data"]
check("归档后默认列表不含", all(row["id"] != cid for row in rows["list"]), "仍在默认列表")

rows = call(
    "POST",
    "/api/agent/conversations/list",
    {"page": 1, "pageSize": 100, "includeArchived": True},
    token,
)["data"]
check("includeArchived 能查到", any(row["id"] == cid for row in rows["list"]), "未返回归档会话")

call("POST", "/api/agent/conversations/archive", {"id": cid, "archived": False}, token)
rows = call("POST", "/api/agent/conversations/list", {"page": 1, "pageSize": 100}, token)["data"]
check("取消归档后回到默认列表", any(row["id"] == cid for row in rows["list"]), "未回到列表")

# ---- 分组 ----
group = call("POST", "/api/agent/conversation-groups/create", {"name": "验收分组"}, token)
gid = group["data"]["id"] if group.get("code") == 0 else ""
check("create group", group.get("code") == 0 and bool(gid), str(group))

dup = call("POST", "/api/agent/conversation-groups/create", {"name": "验收分组"}, token)
check("同名分组 → 1001", dup.get("code") == 1001, str(dup.get("code")))

moved = call("POST", "/api/agent/conversations/move", {"id": cid, "groupId": gid}, token)
check("move 到分组", moved.get("code") == 0 and moved["data"]["group_id"] == gid, str(moved))

rows = call(
    "POST", "/api/agent/conversations/list", {"page": 1, "pageSize": 100, "groupId": gid}, token
)["data"]
check("按 groupId 过滤", rows["total"] == 1 and rows["list"][0]["id"] == cid, str(rows["total"]))

bad_move = call("POST", "/api/agent/conversations/move", {"id": cid, "groupId": "no-such"}, token)
check("move 到不存在分组 → 1100", bad_move.get("code") == 1100, str(bad_move.get("code")))

second = call("POST", "/api/agent/conversation-groups/create", {"name": "验收分组2"}, token)["data"]
reordered = call(
    "POST", "/api/agent/conversation-groups/reorder", {"ids": [second["id"], gid]}, token
)
check(
    "reorder 顺序生效",
    reordered.get("code") == 0
    and [g["id"] for g in reordered["data"]["list"]][:2] == [second["id"], gid],
    str(reordered.get("data", {}).get("list")),
)

renamed_group = call(
    "POST", "/api/agent/conversation-groups/update", {"id": gid, "name": "验收分组-改名"}, token
)
check("update group", renamed_group.get("code") == 0 and renamed_group["data"]["name"] == "验收分组-改名", str(renamed_group))

deleted_group = call("POST", "/api/agent/conversation-groups/delete", {"id": gid}, token)
check("delete group", deleted_group.get("code") == 0, str(deleted_group))
check(
    "删分组不删会话（会话回到未分组）",
    cid in (deleted_group.get("data") or {}).get("movedConversationIds", []),
    str(deleted_group.get("data")),
)

groups = call("POST", "/api/agent/conversation-groups/list", {}, token)["data"]
check("分组列表已不含被删分组", all(g["id"] != gid for g in groups["list"]), str(groups["total"]))

# ---- 软删 ----
deleted = call("POST", "/api/agent/conversations/delete", {"id": cid}, token)
check("delete 会话", deleted.get("code") == 0 and deleted["data"]["deleted"] is True, str(deleted))

again = call("POST", "/api/agent/conversations/delete", {"id": cid}, token)
check("重复删除幂等", again.get("code") == 0 and again["data"]["deleted"] is True, str(again))

detail = call("GET", f"/api/agent/conversations/{cid}", None, token)
check("删除后详情 → 1100", detail.get("code") == 1100, str(detail.get("code")))

rows = call("POST", "/api/agent/conversations/list", {"page": 1, "pageSize": 100}, token)["data"]
check("删除后列表不含", all(row["id"] != cid for row in rows["list"]), "仍在列表")

# 清理第二个分组
call("POST", "/api/agent/conversation-groups/delete", {"id": second["id"]}, token)

print()
print(f"结果: {len(passed)} 通过, {len(failed)} 失败")
if failed:
    print("失败项: " + ", ".join(failed))
    raise SystemExit(1)
