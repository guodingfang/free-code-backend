# 取证脚本（按日期归档）

> 供 [`全流程导读-八个服务逐站详解.md`](../全流程导读-八个服务逐站详解.md) §13 复跑用。
> 除 `2026-12-03-ocr-probe.js` 会**真的打一次 OCR**（只读，不写任何库）外，其余全部只读
> （`SELECT` / `find` / `aggregate`），不改任何数据。

## 为什么留这份

文档里每个数字都写了具体值（400 篇 / 5886 切块 / 15 条真实流量 / 1 道评测题 / OCR 1495ms …）。
半年后看到这些数字的人一定会问"这是怎么算的、现在还准吗"。
把查询脚本一起入库，比在正文里贴一堆临时 SQL 更难腐烂。

## 怎么跑

在仓库根目录执行。

```powershell
# MySQL —— 必须用 cmd /c 重定向：
#   PowerShell 的管道会按 GBK 重编码，中文条件与注释都会坏
cmd /c "docker exec -i free-mysql mysql -uroot -proot free_knowledge --default-character-set=utf8mb4 -N < docs\evidence\2026-12-02-knowledge.sql"

# MongoDB —— 必须先 docker cp：
#   多行 JS 走 PowerShell 管道喂给 `docker exec -i mongosh` 时，
#   换行与中文都会被破坏（表现为 SyntaxError 出现在莫名其妙的位置）
docker cp docs\evidence\2026-12-02-eval.js free-mongodb:/tmp/qe.js
docker exec -i free-mongodb mongosh --quiet -f /tmp/qe.js

# free-ocr —— 纯 HTTP，直接 node 跑（服务需在 8086）
node docs\evidence\2026-12-03-ocr-probe.js
```

Qdrant 只读一次 collection 概况，不需要脚本：

```powershell
Invoke-RestMethod -Uri 'http://127.0.0.1:6333/collections/rq_chunks_v1' `
  -Headers @{'api-key'='free-code-qdrant-dev'} | ConvertTo-Json -Depth 4
```

## 文件对照

| 文件 | 目标 | 查什么 |
| --- | --- | --- |
| `2026-12-02-knowledge.sql` | MySQL `free_knowledge` | 文档来源分布、切块类型/长度/向量化状态、关联计数、任务与 job 状态 |
| `2026-12-02-knowledge-detail.sql` | MySQL `free_knowledge` | 旧版本 chunk 残留、指标候选、待确认关联、卡死 job、切块长度直方图 |
| `2026-12-02-page-counts.sql` | MySQL `free_page` | 页面/版本/环境指针/组件/数据源/字典/ACL 计数 |
| `2026-12-02-ai-growth.js` | Mongo `free_ai` | `ai_gen_metrics` 按场景/outcome/source 分组、按天分布、adoption 分布 |
| `2026-12-02-ai-items.js` | Mongo `free_ai` | 质量项逐条明细、候选、协作样本、真实流量（`source=user`）逐条 |
| `2026-12-02-eval.js` | Mongo `free_eval` | 各集合计数、题库、任务列表、判据 |
| `2026-12-02-eval-detail.js` | Mongo `free_eval` | 判据原文、题库元数据、逐题结果原文（含 44 条断言的通过情况） |
| `2026-12-02-knowledge-mongo.js` | Mongo `free_knowledge` | 范例池分布（enabled/quality/hitCount）、页面逻辑快照、正文集合 |
| `2026-12-03-ocr-probe.js` | HTTP `:8086` free-ocr | 打一次真实 `/ocr`：服务端耗时、置信度、行数、首行 box、UTF-8 正文 |

## 注意

- 这些是**按日期的快照脚本**，不是长期可用的运维工具；表结构变了它们会失效。
- 脚本里的库名是写死的（`free_knowledge` / `free_eval` 等），换环境要改。
- `2026-12-02-knowledge-detail.sql` 里有几处依赖 `information_schema` 的列探测，
  是为了容忍各环境列名差异；**查不到列时会报错退出，属预期**。
- **`ocr-probe.js` 用 node 而不是 PowerShell 是有原因的**：PS 5.1 的 `Invoke-RestMethod`
  在响应头缺 charset 时按 Latin-1 解码，会把中文变成乱码（`éæ±è¯´ææä¹¦`）。
  那是客户端解码问题，不是服务问题 —— 但很容易被当成"服务编码坏了"去查错方向。

