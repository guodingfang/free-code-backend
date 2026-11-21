"""从历史生成结果里挖掘范例，灌进 free-knowledge 的范例池。

只收「校验零错误」的页面草稿：
有 error 的产物本身不可信，拿它当 few-shot 范例会把模型教坏。

用法（凭据只从环境读）：
    set KNOWLEDGE_INTERNAL_TOKEN=<与 free-knowledge knowledge.internal.token 一致>
    python scripts/ingest-exemplars.py --dry-run
    python scripts/ingest-exemplars.py --limit 300

为什么单独一个脚本而不是让服务自己扫 Redis：
Redis 里是 agent 的运行时状态，服务不该依赖它；挖掘是一次性运维动作，
产物落到 free-knowledge 的 Mongo 里，服务只读自己的库。
"""

from __future__ import annotations

import argparse
import json
import os
import urllib.error
import urllib.request
from typing import Any

KNOWLEDGE = os.getenv("FREE_AGENT_KNOWLEDGE_URL", "http://127.0.0.1:8084")
REDIS_URL = os.getenv("FREE_AGENT_REDIS_URL", "redis://127.0.0.1:6379/0")
TOKEN = os.getenv("KNOWLEDGE_INTERNAL_TOKEN", "")
BATCH = 50


def is_question(prompt: str) -> bool:
    """区分「要一个页面」和「问一个问题」。

    问句（有哪些组件 / 这个字段是什么）不该进范例池：
    它们的产出是问答，而范例池的用途是「照着搭页面」。
    只要出现了页面类名词就不算问句（"怎么做一个明细表" 是需求不是提问）。
    """
    page_words = ("页面", "页", "表", "图", "看板", "卡", "表单", "弹框", "大屏")
    if any(word in prompt for word in page_words):
        return False
    question_words = ("有哪些", "是什么", "为什么", "怎么", "如何", "多少")
    return any(word in prompt for word in question_words)


def collect(limit: int) -> list[dict[str, Any]]:
    try:
        import redis  # type: ignore[import-untyped]
    except ImportError as exc:  # pragma: no cover
        raise SystemExit("需要 redis 包：在 free-code-python 的 venv 里运行本脚本") from exc

    client = redis.from_url(REDIS_URL, decode_responses=True)
    items: list[dict[str, Any]] = []
    seen_hashes: set[str] = set()
    scanned = 0
    for key in client.scan_iter("free-agent:run:*", count=1000):
        raw = client.get(key)
        if not raw:
            continue
        try:
            run = json.loads(raw)
        except Exception:
            continue
        agent = ((run.get("result") or {}).get("agent") or {})
        if agent.get("kind") not in ("page_draft", "page_modify"):
            continue
        scanned += 1
        artifacts = agent.get("artifacts") or {}
        validation = artifacts.get("validation")
        if not isinstance(validation, dict) or (validation.get("errors") or []):
            continue
        schema = artifacts.get("schema") or {}
        if not schema.get("elements"):
            continue
        prompt = (run.get("goal") or "").strip()
        # 太短的需求（"继续" / "再大一点"）没有检索价值，不要进池
        if len(prompt) < 8:
            continue
        # 提问类需求不是「要一个页面」，拿它当范例会教模型答问题而不是搭页面
        if is_question(prompt):
            continue
        hash_key = json.dumps(schema, sort_keys=True, ensure_ascii=False)
        fingerprint = str(hash(hash_key))
        if fingerprint in seen_hashes:
            continue
        seen_hashes.add(fingerprint)
        items.append(
            {
                "prompt": prompt,
                "moduleId": schema.get("moduleId"),
                "sourceRunId": run.get("id"),
                "scene": agent.get("kind"),
                "warningCount": len(validation.get("warnings") or []),
                "schema": schema,
            }
        )
        if limit and len(items) >= limit:
            break
    print(f"扫描草稿 {scanned} 份，收集到范例 {len(items)} 条")
    return items


def post(path: str, body: dict[str, Any]) -> dict[str, Any]:
    req = urllib.request.Request(
        KNOWLEDGE + path,
        data=json.dumps(body, ensure_ascii=False).encode(),
        headers={"Content-Type": "application/json", "X-Internal-Token": TOKEN},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=120) as resp:
            return json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as exc:
        return {"code": exc.code, "message": exc.read().decode("utf-8", "replace")[:200]}


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true", help="只统计，不入库")
    parser.add_argument("--limit", type=int, default=300, help="最多入库多少条（0=不限）")
    args = parser.parse_args()

    if not TOKEN and not args.dry_run:
        raise SystemExit("set KNOWLEDGE_INTERNAL_TOKEN first")

    items = collect(args.limit)
    if args.dry_run:
        print("--dry-run：未入库")
        for item in items[:5]:
            print(f"  {item['scene']} | {item['prompt'][:40]}… | warnings={item['warningCount']}")
        return

    written = 0
    skipped = 0
    for start in range(0, len(items), BATCH):
        chunk = items[start:start + BATCH]
        payload = post("/internal/knowledge/exemplars/ingest", {"items": chunk})
        data = payload.get("data") or {}
        if payload.get("code") != 0:
            print(f"  批次 {start} 失败: {json.dumps(payload, ensure_ascii=False)[:200]}")
            continue
        written += int(data.get("written") or 0)
        skipped += int(data.get("skipped") or 0)
        print(f"  批次 {start}：写入 {data.get('written')}，跳过 {data.get('skipped')}")

    print(f"\n完成：写入 {written} 条，跳过 {skipped} 条")


if __name__ == "__main__":
    main()
