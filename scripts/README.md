# scripts 目录说明

## 这里放什么

```text
运维 / 开发辅助脚本。不含评测执行器 —— 评测已全部内建到 free-eval 服务。
```

## 现有脚本

| 脚本 | 用途 |
| --- | --- |
| `run-dev.ps1` | 本地一键起 5 个服务 |
| `run-free-ai.ps1` | 单独起 free-ai（从 .env 加载密钥） |
| `run-knowledge-dev.ps1` | 单独起 free-knowledge（带向量/OCR 环境变量） |
| `publish-pages.ps1` | 批量发布页面（按模块或 pageId），一次发布到多个环境；`-DryRun` 先核对目标（2026-12-22 版本号语义化配套） |
| `migrate-page-version-semver.js` | Mongo 侧版本号迁移（`page_schemas` / `page_schema_versions` / `rq_page_logic` 的整数 → `1.0.N`），与 `sql/V31__page_semver_version.sql` 配套，幂等 |
| `check-java-style.mjs` | 代码风格检查 |
| `check-reference-selection.py` | 验证参考页面选样走的是 ngram 索引 |
| `ingest-exemplars.py` | 范例池播种 |
| `mine-component-observations.py` | 组件知识自愈（sync → ingest → reconcile） |

## 已删除的历史脚本（不要再找）

| 已删 | 为什么 |
| --- | --- |
| `eval/*.mjs`（8 个，含 2022 行的主脚本） | 评测整体迁入 `free-eval`（2026-11-26） |
| `run-eval-runner.ps1` | 执行器内建，不再需要外部 runner |
| `migrate-eval-data.js` | 一次性迁移工具，迁移已完成且源数据已删 |

`migrate-eval-data.js` 值得单说：它把 `free_ai` 的 7 个 `ai_eval_*` 集合复制到 `free_eval`。
迁移验证通过后，`free_ai` 侧的副本已于 2026-11-26 **连同源数据一起删除**
（删前用 `mongodump` 备份到仓库外的 `_mongo-backup/`）。
再跑这个脚本会因源集合不存在而失败，所以它没有留存价值 —— 需要时查 git 历史。

## 评测现在怎么跑

```text
POST /api/ai/eval/runs/start   {"mode":"struct"}   ← 提交任务
GET  /api/ai/eval/runs/{taskId}                    ← 看进度
GET  /api/ai/eval/regression/latest                ← 看结果与回归
```

执行器是 `free-eval` 里的 `EvalExecutorService`（`@Scheduled` 每 20 秒轮询）。
