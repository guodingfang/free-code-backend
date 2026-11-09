#!/usr/bin/env bash
# 重新导出面向前端的 OpenAPI 文档。
#
# 前置：free-system(8081)、free-page(8082)、free-ai(8083)、free-knowledge(8084) 正在运行。
# 若文档过期（代码改了注解 / 加了接口），重跑本脚本即可，不要手改 JSON。
#
# 用法：
#   ./export.sh                        # 默认从宿主机 8081/8082/8083/8084 拉取
#   ./export.sh 9081 9082 9083 9084    # 自定义端口
set -euo pipefail

SYSTEM_PORT="${1:-8081}"
PAGE_PORT="${2:-8082}"
AI_PORT="${3:-8083}"
KNOWLEDGE_PORT="${4:-8084}"
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT="$DIR/free-code-api.json"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

fetch() {
  local name="$1" port="$2" dest="$3"
  if ! curl -sf --max-time 20 "http://localhost:$port/v3/api-docs" -o "$dest"; then
    echo "❌ 无法从 localhost:$port 获取 $name 的 /v3/api-docs" >&2
    echo "   请确认服务已启动，且该端口在宿主机可达。" >&2
    echo "   注意：docker compose 中业务服务是 expose 而非 ports，" >&2
    echo "   容器内运行时应改从容器内拉取（见 docs/openapi/README.md）。" >&2
    exit 1
  fi
  echo "  ✓ $name localhost:$port → $(wc -c < "$dest") 字节"
}

echo "拉取规格..."
fetch "free-system" "$SYSTEM_PORT" "$TMP/system.json"
fetch "free-page" "$PAGE_PORT" "$TMP/page.json"
fetch "free-ai" "$AI_PORT" "$TMP/ai.json"
fetch "free-knowledge" "$KNOWLEDGE_PORT" "$TMP/knowledge.json"

echo "合并..."
PYTHONIOENCODING=utf-8 "${PYTHON:-python}" "$DIR/merge-openapi.py" \
  "$TMP/system.json" "$TMP/page.json" "$TMP/ai.json" "$TMP/knowledge.json" "$OUT"

echo
echo "完成。把 $OUT 交给前端导入 Apifox / Postman / Insomnia 即可。"
