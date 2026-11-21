"""从存量「校验零错误」的 PageSchema 里挖掘组件属性的真实取值类型。

这是自成长闭环的证据层：契约是「组件作者声明的」，观测是「模型实际写出来的」。
两者矛盾时才知道该改契约还是该改提示词 —— 实测 `Title.level` 契约写 string、
枚举却是 [1..6] 数字，模型写整数被判错，那批假 PROP_TYPE 告警就是靠这个发现的。

用法（需要 free-agent 的 Redis 与网关 JWT）：
    set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD
    python scripts/mine-component-observations.py --dry-run     # 只看报告，不上报
    python scripts/mine-component-observations.py              # 聚合并上报

只统计**零校验错误**的草稿：有 error 的结果本身不可信，用它当「标准写法」会教坏提示词。
"""

from __future__ import annotations

import argparse
import json
import os
import urllib.error
import urllib.request
from collections import Counter, defaultdict
from typing import Any

BASE = os.getenv("FREE_AGENT_BASE_URL", "http://127.0.0.1:8080")
REDIS_URL = os.getenv("FREE_AGENT_REDIS_URL", "redis://127.0.0.1:6379/0")
USER = os.getenv("FREE_AGENT_TEST_USER", "")
PASSWORD = os.getenv("FREE_AGENT_TEST_PASSWORD", "")

# 与 ComponentPropsChecker.flattenProps 对齐：嵌套对象拍平一层，用点分路径
MAX_FLATTEN_DEPTH = 2


def json_type(value: Any) -> str | None:
    if isinstance(value, bool):
        return "boolean"
    if isinstance(value, int):
        return "integer"
    if isinstance(value, float):
        return "number"
    if isinstance(value, str):
        return "string"
    if isinstance(value, list):
        return "array"
    if isinstance(value, dict):
        return "object"
    return None


def flatten(props: dict[str, Any], prefix: str = "", depth: int = 0) -> list[tuple[str, Any]]:
    out: list[tuple[str, Any]] = []
    for key, value in props.items():
        path = f"{prefix}{key}"
        if isinstance(value, dict) and value and depth + 1 < MAX_FLATTEN_DEPTH:
            out.extend(flatten(value, path + ".", depth + 1))
        else:
            out.append((path, value))
    return out


def walk_elements(elements: list[Any], sink: Any) -> None:
    """遍历元素树，把 (组件类型, props) 交给 sink。"""
    for element in elements or []:
        if not isinstance(element, dict):
            continue
        comp_type = element.get("type")
        config = element.get("config")
        props = config.get("props") if isinstance(config, dict) else None
        if isinstance(comp_type, str) and isinstance(props, dict) and props:
            sink(comp_type, props)
        walk_elements(element.get("elements") or [], sink)


def mine() -> tuple[dict[tuple[str, str], Counter], int, int]:
    """返回 ({(type, prop): Counter(类型→次数)}, 扫描草稿数, 采用草稿数)"""
    try:
        import redis  # type: ignore[import-untyped]
    except ImportError as exc:  # pragma: no cover
        raise SystemExit("需要 redis 包：在 free-code-python 的 venv 里运行本脚本") from exc

    client = redis.from_url(REDIS_URL, decode_responses=True)
    observations: dict[tuple[str, str], Counter] = defaultdict(Counter)
    scanned = 0
    used = 0

    def sink(comp_type: str, props: dict[str, Any]) -> None:
        for path, value in flatten(props):
            kind = json_type(value)
            if kind is None:
                continue
            observations[(comp_type, path)][kind] += 1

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
        # 只信零错误结果；没有校验信息的旧数据也不采用（无法判断质量）
        if not isinstance(validation, dict) or (validation.get("errors") or []):
            continue
        schema = artifacts.get("schema") or {}
        if not schema.get("elements"):
            continue
        used += 1
        walk_elements(schema.get("elements") or [], sink)

    return observations, scanned, used


def declared_types(types: set[str], token: str) -> dict[tuple[str, str], str]:
    """读契约里声明的类型，用于立刻看出「声明 vs 实测」的偏差。"""
    out: dict[tuple[str, str], str] = {}
    for comp_type in sorted(types):
        url = f"{BASE}/api/knowledge/components/detail?type={urllib.parse.quote(comp_type)}"
        req = urllib.request.Request(url, headers={"Authorization": f"Bearer {token}"})
        try:
            with urllib.request.urlopen(req, timeout=20) as resp:
                payload = json.loads(resp.read().decode("utf-8", "replace"))
        except (urllib.error.HTTPError, urllib.error.URLError):
            continue
        data = payload.get("data") or {}
        for prop, descriptor in (data.get("propsSchema") or {}).items():
            if isinstance(descriptor, dict):
                kind = descriptor.get("type")
            elif isinstance(descriptor, str):
                kind = descriptor
            else:
                kind = None
            if isinstance(kind, str):
                out[(comp_type, prop)] = kind
    return out


def login() -> str:
    if not USER or not PASSWORD:
        raise SystemExit("set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD first")
    body = json.dumps({"username": USER, "password": PASSWORD}).encode()
    req = urllib.request.Request(
        BASE + "/api/auth/login", data=body, headers={"Content-Type": "application/json"}
    )
    return json.loads(urllib.request.urlopen(req, timeout=20).read())["data"]["token"]


def post_ingest(items: list[dict[str, Any]], token: str) -> dict[str, Any]:
    body = json.dumps({"items": items}, ensure_ascii=False).encode()
    req = urllib.request.Request(
        BASE + "/api/knowledge/components/observations/ingest",
        data=body,
        headers={"Content-Type": "application/json", "Authorization": f"Bearer {token}"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            return json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as exc:
        return {"code": exc.code, "message": exc.read().decode("utf-8", "replace")[:200]}


def compatible(declared: str, observed: str) -> bool:
    """与校验器 ComponentPropsChecker.matchesType 对齐：number 接受整数。

    不对齐的话报告会被「声明 number、实测 integer」这类假偏差淹没 ——
    第一次跑时 87 条 Col.span 就把真正的问题挤到了后面。
    """
    family = {"int": "integer", "long": "integer", "float": "number", "double": "number"}
    decl = family.get(declared, declared)
    obs = family.get(observed, observed)
    if decl == obs:
        return True
    return decl == "number" and obs == "integer"


def _post(token: str, path: str, body: dict[str, Any] | None = None, timeout: int = 120) -> dict[str, Any]:
    data = json.dumps(body, ensure_ascii=False).encode() if body is not None else b""
    req = urllib.request.Request(
        BASE + path,
        data=data,
        headers={"Content-Type": "application/json", "Authorization": f"Bearer {token}"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as exc:
        return {"code": exc.code, "message": exc.read().decode("utf-8", "replace")[:200]}


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true", help="只打印报告，不写入")
    parser.add_argument("--min-samples", type=int, default=3, help="报告里只显示样本数达标的偏差")
    parser.add_argument("--top", type=int, default=20, help="报告显示前 N 条偏差")
    parser.add_argument(
        "--reconcile",
        action="store_true",
        help="上报后用观测修正派生契约（只改无 enum 且声明 string 的属性）",
    )
    parser.add_argument(
        "--no-sync",
        action="store_true",
        help="跳过 components/sync。默认先同步再修正：sync 会用描述符重新派生契约，"
        "会把 reconcile 的修正覆盖回原值，所以顺序必须是 sync → ingest → reconcile",
    )
    args = parser.parse_args()

    token = login()

    # 顺序很重要：sync 会按描述符重新派生契约，
    # 放在 reconcile 之后会把修正覆盖掉（实测 pageSize 就这样被还原成 string）。
    if not args.no_sync and not args.dry_run:
        sync_result = _post(token, "/api/knowledge/components/sync", {}, timeout=300)
        print("组件契约同步:", json.dumps(sync_result.get("data") or sync_result, ensure_ascii=False)[:180])
        print()

    observations, scanned, used = mine()
    print(f"扫描草稿 {scanned} 份，采用（零校验错误）{used} 份")
    print(f"观测到 {len(observations)} 个 (组件, 属性) 组合")

    types = {comp for comp, _ in observations}
    declared = declared_types(types, token)

    items: list[dict[str, Any]] = []
    conflicts: list[tuple[int, str, str, str, str]] = []
    for (comp_type, prop), counter in observations.items():
        total = sum(counter.values())
        dominant, dominant_count = counter.most_common(1)[0]
        decl = declared.get((comp_type, prop))
        items.append(
            {
                "componentType": comp_type,
                "propPath": prop,
                "typeCounts": dict(counter),
                "sampleCount": total,
                "declaredType": decl,
            }
        )
        if (
            decl
            and not compatible(decl, dominant)
            and dominant_count / total >= 0.8
            and total >= args.min_samples
        ):
            conflicts.append((total, comp_type, prop, decl, dominant))

    conflicts.sort(reverse=True)
    print()
    print(f"=== 契约与实测偏差（样本 ≥{args.min_samples}，主类型占比 ≥80%）：{len(conflicts)} 条")
    if conflicts:
        print(f"{'样本':>6}  {'组件':14} {'属性':22} {'声明':10} {'实测'}")
        for total, comp_type, prop, decl, dominant in conflicts[: args.top]:
            print(f"{total:>6}  {comp_type:14} {prop:22} {decl:10} {dominant}")
    else:
        print("（无偏差：契约声明与模型实际写法一致）")

    if args.dry_run:
        print("\n--dry-run：未写入")
        return

    result = _post(token, "/api/knowledge/components/observations/ingest", {"items": items}, timeout=120)
    print()
    print("上报结果:", json.dumps(result.get("data") or result, ensure_ascii=False))
    stats = urllib.request.Request(
        BASE + "/api/knowledge/components/observations/stats",
        headers={"Authorization": f"Bearer {token}"},
    )
    with urllib.request.urlopen(stats, timeout=20) as resp:
        print("观测总览:", resp.read().decode("utf-8", "replace"))

    if args.reconcile:
        payload = _post(token, "/api/knowledge/components/knowledge/reconcile?minSamples=10", None)
        data = payload.get("data") or {}
        print()
        print(
            f"契约修正：改了 {data.get('changed', 0)} 个属性，"
            f"跳过 {data.get('skippedWithEnum', 0)} 个（有 enum，模型写错要靠提示词）、"
            f"{data.get('skippedOwnedSource', 0)} 条（人工/registry 契约）"
        )
        for change in data.get("changes") or []:
            print(
                f"  {change['componentType']}.{change['propPath']}: "
                f"{change['from']} → {change['to']}（{change['sampleCount']} 个样本）"
            )


if __name__ == "__main__":
    main()
