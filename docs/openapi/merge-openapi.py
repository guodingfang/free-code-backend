#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
把 free-system / free-page / free-ai / free-knowledge 服务的 OpenAPI 规格合并成一份前端可用的文档。

为什么需要合并：各服务各自暴露 /v3/api-docs，且网关没有为文档端点配置路由，
前端拿到多份分离的规格后还要自行拼 base URL，体验很差。

合并的安全性依据（已实测）：
  - 各规格的 paths 无重叠（唯一共同的 /health 是内部探针，见下）
  - components.schemas 中同名 schema 由同一套 free-common 生成，定义一致；
    若出现同名不同义，脚本会直接失败，要求人工裁决，不会静默覆盖

用法：
  python merge-openapi.py <free-system.json> <free-page.json> <free-ai.json> <free-knowledge.json> <输出路径>
"""
import json
import sys

# 网关的白名单路径（见 free-gateway AuthGlobalFilter.WHITE_LIST）：无需 Bearer token
PUBLIC_EXACT = {
    "/api/auth/login",
    "/api/auth/refresh",
    "/api/auth/logout",
    "/api/auth/exchange",
    "/api/pages/published",
}
PUBLIC_PREFIX = ("/api/demo",)

# /health 是容器健康检查探针：不在网关白名单里，且 RouteConfig 没有为它配路由，
# 即前端经网关根本访问不到。放进面向前端的文档只会造成困惑，故剔除。
# /internal/** 由 X-Internal-Token 保护、不经网关，同样不属于前端契约。
DROP_PATHS = {"/health"}
DROP_PREFIXES = ("/internal/",)


def is_public(path: str) -> bool:
    return path in PUBLIC_EXACT or path.startswith(PUBLIC_PREFIX)


def load(path: str) -> dict:
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def merge(specs: list[dict]) -> dict:
    merged = {
        "openapi": "3.0.3",
        "info": {
            "title": "Free-Code 低代码平台 API",
            "version": "1.0.0",
            "description": (
                "本文档由各服务的 SpringDoc/Knife4j 注解自动导出合并而成，"
                "与代码同源。\n\n"
                "**统一入口**：所有请求经网关 `http://localhost:8080`，路径已含 `/api` 前缀。\n\n"
                "**鉴权**：除标注为公开的接口外，均需在请求头携带 `Authorization: Bearer <accessToken>`。\n"
                "accessToken 有效期较短（见登录接口返回的 `expiresIn`），过期后用 refreshToken 换取新的。\n\n"
                "**SSE**：`POST /api/ai/chat/stream` 成功时返回 `text/event-stream`，"
                "事件协议见 `docs/AI大模型服务设计文档.md`；流开始前的错误仍是普通 JSON `R`。"
            ),
        },
        "servers": [
            {"url": "http://localhost:8080", "description": "网关统一入口（推荐）"},
        ],
        "tags": [],
        "paths": {},
        "components": {
            "securitySchemes": {
                "bearerAuth": {
                    "type": "http",
                    "scheme": "bearer",
                    "bearerFormat": "JWT",
                    "description": "登录接口返回的 accessToken，填入时不要带 `Bearer ` 前缀（Swagger UI 会自动加）",
                }
            }
        },
        # 全局默认要求鉴权；白名单接口在下面单独覆盖为 security: []
        "security": [{"bearerAuth": []}],
    }

    seen_tags = set()

    for spec in specs:
        # ---- tags 按 name 去重 ----
        for tag in spec.get("tags", []):
            if tag["name"] not in seen_tags:
                seen_tags.add(tag["name"])
                merged["tags"].append(tag)

        # ---- paths 合并 ----
        for path, item in spec.get("paths", {}).items():
            if path in DROP_PATHS or path.startswith(DROP_PREFIXES):
                continue
            if path in merged["paths"]:
                raise SystemExit(
                    f"路径冲突：{path} 在多个规格中都存在。"
                    f"合并前需要先确认语义是否一致。"
                )
            # 白名单接口标记为免鉴权
            if is_public(path):
                for op in item.values():
                    if isinstance(op, dict) and "responses" in op:
                        op["security"] = []
            merged["paths"][path] = item

        # ---- components 各子键合并 ----
        for key, value in spec.get("components", {}).items():
            bucket = merged["components"].setdefault(key, {})
            for name, definition in value.items():
                if name in bucket and json.dumps(
                    bucket[name], sort_keys=True
                ) != json.dumps(definition, sort_keys=True):
                    raise SystemExit(
                        f"components.{key}.{name} 在多个规格中定义不同，"
                        f"合并会产生歧义，需先人工裁决。"
                    )
                bucket[name] = definition

    # 只保留仍被路径引用的分组（剔除 /internal、/health 后可能留下空分组）
    used_tags = {
        tag
        for item in merged["paths"].values()
        for op in item.values()
        if isinstance(op, dict) and "responses" in op
        for tag in op.get("tags", [])
    }
    merged["tags"] = [tag for tag in merged["tags"] if tag["name"] in used_tags]
    declared = {tag["name"] for tag in merged["tags"]}
    for tag in sorted(used_tags - declared):
        merged["tags"].append({"name": tag})

    return merged


def main() -> None:
    if len(sys.argv) < 3:
        raise SystemExit(__doc__)
    *inputs, out = sys.argv[1:]
    merged = merge([load(path) for path in inputs])

    with open(out, "w", encoding="utf-8") as f:
        json.dump(merged, f, ensure_ascii=False, indent=2, sort_keys=False)
        f.write("\n")

    ops = sum(
        1
        for item in merged["paths"].values()
        for op in item.values()
        if isinstance(op, dict) and "responses" in op
    )
    print(
        f"已写出 {out}\n"
        f"  路径 {len(merged['paths'])} 个 / 操作 {ops} 个\n"
        f"  标签 {len(merged['tags'])} 个 / schema {len(merged['components'].get('schemas', {}))} 个"
    )


if __name__ == "__main__":
    main()
