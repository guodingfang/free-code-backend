"""Probe page schema save/read round-trip for overlays / styleSetIds.

Run against a live stack. Creates a scratch page, writes a schema carrying both
new top-level fields, then verifies they come back from every read path that
matters. Cleans up the page at the end.
"""

from __future__ import annotations

import json
import os
import time
import urllib.error
import urllib.request

BASE = os.getenv("FREE_AGENT_BASE_URL", "http://127.0.0.1:8080")
USER = os.getenv("FREE_AGENT_TEST_USER", "")
PASSWORD = os.getenv("FREE_AGENT_TEST_PASSWORD", "")


def post(path: str, body: dict, token: str | None = None, timeout: int = 60) -> dict:
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(
        BASE + path, data=json.dumps(body).encode(), headers=headers, method="POST"
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode())


def get(path: str, token: str | None = None, timeout: int = 60) -> dict:
    headers = {}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(BASE + path, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode())


OVERLAY = {
    "id": "overlay_8f2c1a",
    "kind": "modal",
    "name": "新增客户",
    "title": "新增客户",
    "visibleVar": "overlay_1_visible",
    "zIndex": 2100,
    "width": "640px",
    "elements": [{"id": "form_1", "type": "Form", "name": "表单"}],
    "elementsMap": {
        "form_1": {
            "id": "form_1",
            "type": "Form",
            "name": "表单",
            "config": {"props": {}, "style": {}, "events": [], "api": {}},
        }
    },
    "config": {
        "events": [
            {
                "nickName": "确认",
                "eventName": "onConfirm",
                "actions": [{"type": "callApi", "params": {"apiId": "saveCustomer"}}],
            }
        ],
        "closeOnClickModal": False,
        "showFooter": True,
        "confirmText": "确定",
        "cancelText": "取消",
    },
}


def schema(page_name: str) -> dict:
    return {
        "pageName": page_name,
        "config": {"props": {}, "style": {}},
        "events": [],
        "apis": {},
        "variables": [
            {
                "name": "overlay_1_visible",
                "defaultValue": False,
                "type": "boolean",
                "description": "新增客户可见变量（弹框内置）",
            }
        ],
        "dicts": [],
        "styleSetIds": ["12", "13"],
        "elements": [{"id": "page_root", "type": "Page", "name": "页面"}],
        "elementsMap": {
            "page_root": {
                "id": "page_root",
                "type": "Page",
                "name": "页面",
                "config": {"props": {}, "style": {}},
            }
        },
        "overlays": [OVERLAY],
    }


def check(label: str, payload: dict, ok_only: bool = True) -> bool:
    overlays = payload.get("overlays")
    style_sets = payload.get("styleSetIds")
    good = isinstance(overlays, list) and len(overlays) == 1 and overlays[0].get("id") == "overlay_8f2c1a"
    good = good and style_sets == ["12", "13"]
    mark = "PASS" if good else "FAIL"
    print(f"  [{mark}] {label}: overlays={len(overlays) if isinstance(overlays, list) else overlays} "
          f"styleSetIds={style_sets}")
    if not good and ok_only:
        print("        payload keys:", sorted(payload.keys()))
    return good


if not USER or not PASSWORD:
    raise SystemExit("set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD first")

token = post("/api/auth/login", {"username": USER, "password": PASSWORD})["data"]["token"]
name = f"弹框契约验证-{int(time.time())}"
created = post("/api/pages/create", {"name": name}, token)["data"]
page_id = created["id"]
print("page:", page_id)

failures: list[str] = []
try:
    post("/api/pages/update", {"id": page_id, "schema": schema(name)}, token)

    detail = get(f"/api/pages/detail?id={page_id}", token)["data"]
    if not check("detail", detail.get("schema") or detail):
        failures.append("detail")

    boot = get(f"/api/pages/bootstrap?id={page_id}", token)["data"]
    if not check("bootstrap", boot.get("page") or {}):
        failures.append("bootstrap")

    dev = get(f"/api/pages/published?env=dev&id={page_id}")
    if not check("published?env=dev", dev.get("data", {}).get("page") or {}):
        failures.append("published-dev")

    # 发布到 prod，并验证快照冻结
    post("/api/pages/publish", {"id": page_id, "env": "prod"}, token)
    prod = get(f"/api/pages/published?env=prod&id={page_id}")
    prod_page = prod.get("data", {}).get("page") or {}
    if not check("published?env=prod", prod_page):
        failures.append("published-prod")

    # 改工作副本（清空 overlays）后，prod 快照必须不变
    cleared = schema(name)
    cleared["overlays"] = []
    cleared["styleSetIds"] = []
    post("/api/pages/update", {"id": page_id, "schema": cleared}, token)
    prod2 = get(f"/api/pages/published?env=prod&id={page_id}")
    if not check("published?env=prod (冻结后)", prod2.get("data", {}).get("page") or {}):
        failures.append("published-prod-frozen")

    # [] 不能被归一成 null
    dev2 = get(f"/api/pages/published?env=dev&id={page_id}")
    dev_page = dev2.get("data", {}).get("page") or {}
    empty_ok = dev_page.get("overlays") == [] and dev_page.get("styleSetIds") == []
    print(f"  [{'PASS' if empty_ok else 'FAIL'}] 空值语义: overlays={dev_page.get('overlays')} "
          f"styleSetIds={dev_page.get('styleSetIds')}")
    if not empty_ok:
        failures.append("empty-semantics")

    # 缺省 = 保留旧值（旧客户端不带这两个键保存）
    restored = schema(name)
    post("/api/pages/update", {"id": page_id, "schema": restored}, token)
    legacy = schema(name)
    legacy.pop("overlays")
    legacy.pop("styleSetIds")
    post("/api/pages/update", {"id": page_id, "schema": legacy}, token)
    after = get(f"/api/pages/detail?id={page_id}", token)["data"]
    keep_ok = check("缺省=保留旧值", after.get("schema") or after)
    if not keep_ok:
        failures.append("absent-keeps-old")

    # 复制页面必须带走层
    copied = post("/api/pages/copy", {"id": page_id, "name": name + "-副本"}, token)["data"]
    copy_id = copied["id"]
    try:
        copy_detail = get(f"/api/pages/detail?id={copy_id}", token)["data"]
        if not check("copy", copy_detail.get("schema") or copy_detail):
            failures.append("copy")
    finally:
        post("/api/pages/delete", {"id": copy_id}, token)

    # 保存为模板 → 模板建页
    post("/api/pages/template", {"id": page_id, "name": name + "-模板"}, token)
    templates = post("/api/templates/list", {"page": 1, "pageSize": 20}, token)["data"]["list"]
    mine = next((t for t in templates if t.get("name") == name + "-模板"), None)
    if mine:
        tpl_schema = (mine.get("schema") or {})
        if not check("template.schema", tpl_schema):
            failures.append("template")
        made = post("/api/templates/create-page", {"id": mine["id"], "name": name + "-模板页"}, token)["data"]
        made_id = made["id"]
        try:
            made_detail = get(f"/api/pages/detail?id={made_id}", token)["data"]
            if not check("template→page", made_detail.get("schema") or made_detail):
                failures.append("template-page")
        finally:
            post("/api/pages/delete", {"id": made_id}, token)
    else:
        print("  [SKIP] 模板未出现在列表里")
        failures.append("template-missing")
finally:
    post("/api/pages/delete", {"id": page_id}, token)

print()
print("RESULT:", "ALL PASS" if not failures else "FAILED -> " + ", ".join(failures))
