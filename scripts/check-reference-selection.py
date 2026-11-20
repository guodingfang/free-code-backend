"""参考页面选样的前后对比验证。

直连 free-knowledge 的内部接口（需 X-Internal-Token），验证三点：
  1. 相关需求能命中页面
  2. 无关需求返回空（不再退回「最近 N 个」）
  3. 门槛生效（minRatio 过滤掉弱匹配）

这是 P1「修选样」的验收脚本。凭据从环境变量读。
"""

from __future__ import annotations

import json
import os
import urllib.error
import urllib.request

KNOWLEDGE = os.getenv("FREE_AGENT_KNOWLEDGE_URL", "http://127.0.0.1:8084")
TOKEN = os.getenv("KNOWLEDGE_INTERNAL_TOKEN", "")


def reference(query: str, module_id: str | None, limit: int = 3) -> list[dict]:
    body: dict = {"query": query, "limit": limit}
    if module_id:
        body["moduleId"] = module_id
    req = urllib.request.Request(
        KNOWLEDGE + "/internal/knowledge/pages/reference",
        data=json.dumps(body).encode(),
        headers={"Content-Type": "application/json", "X-Internal-Token": TOKEN},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            payload = json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as exc:
        return [{"__error__": f"HTTP {exc.code}: {exc.read().decode('utf-8', 'replace')[:120]}"}]
    if payload.get("code") != 0:
        return [{"__error__": f"code={payload.get('code')} {payload.get('message')}"}]
    return payload.get("data") or []


if not TOKEN:
    raise SystemExit("set KNOWLEDGE_INTERNAL_TOKEN first")

cases = [
    ("相关：营收分析页", "做一个营收分析页，支持按交易单元、日期和交易类型筛选", "2112373170365976578"),
    ("无关：库存盘点", "完全无关的库存盘点系统，要条码扫描", "2112373170365976578"),
    ("无关：问有哪些组件", "系统里有哪些组件", "2112373170365976578"),
    ("相关但跨模块", "营收总览页面", None),
]

print(f"{'用例':22} {'命中':4} 页面名")
print("-" * 72)
for label, query, module_id in cases:
    rows = reference(query, module_id)
    if rows and "__error__" in rows[0]:
        print(f"{label:22} ERR  {rows[0]['__error__']}")
        continue
    names = ", ".join(str(r.get("pageName")) for r in rows) or "（空）"
    print(f"{label:22} {len(rows):<4} {names}")
