# 2026-12-02 数据快照脚本

> 供 [`全流程导读-七个服务逐站详解.md`](../全流程导读-七个服务逐站详解.md) §12 复跑用。
> 全部**只读**（`SELECT` / `find` / `aggregate`），不改任何数据。

## 为什么留这份

文档里每个数字都写了具体值（400 篇 / 5886 切块 / 15 条真实流量 / 1 道评测题 …）。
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
```

Qdrant 只读一次 collection 概况，不需要脚本：

```powershell
Invoke-RestMethod -Uri 'http://127.0.0.1:6333/collections/rq_chunks_v1' `
  -Headers @{'api-key'='free-code-qdrant-dev'} | ConvertTo-Json -Depth 4
```

## 文件对照

| 文件 | 目标库 | 查什么 |
| --- | --- | --- |
| `2026-12-02-knowledge.sql` | `free_knowledge` | 文档来源分布、切块类型/长度/向量化状态、关联计数、任务与 job 状态 |
| `2026-12-02-knowledge-detail.sql` | `free_knowledge` | 旧版本 chunk 残留、指标候选、待确认关联、卡死 job、切块长度直方图 |
| `2026-12-02-page-counts.sql` | `free_page` | 页面/版本/环境指针/组件/数据源/字典/ACL 计数 |
| `2026-12-02-ai-growth.js` | `free_ai` | `ai_gen_metrics` 按场景/outcome/source 分组、按天分布、adoption 分布 |
| `2026-12-02-ai-items.js` | `free_ai` | 质量项逐条明细、候选、协作样本、真实流量（`source=user`）逐条 |
| `2026-12-02-eval.js` | `free_eval` | 各集合计数、题库、任务列表、判据 |
| `2026-12-02-eval-detail.js` | `free_eval` | 判据原文、题库元数据、逐题结果原文（含 44 条断言的通过情况） |
| `2026-12-02-knowledge-mongo.js` | `free_knowledge` | 范例池分布（enabled/quality/hitCount）、页面逻辑快照、正文集合 |

## 注意

- 这些是**某一天的快照脚本**，不是长期可用的运维工具；表结构变了它们会失效。
- 脚本里的库名是写死的（`free_knowledge` / `free_eval` 等），换环境要改。
- `2026-12-02-knowledge-detail.sql` 里有几处依赖 `information_schema` 的列探测，
  是为了容忍各环境列名差异；**查不到列时会报错退出，属预期**。
