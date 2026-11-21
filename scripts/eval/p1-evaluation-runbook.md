# P1 评测手册（检索 + 先规划后生成）

对应设计文档：`docs/P1知识向量与先规划后生成-设计方案.md` §10 D。
评测集：

- 检索：`docs/eval/p1-retrieval-queries.json`（30 条）
- 页面：`docs/eval/p1-page-golden-samples.json`（20 条）

> 本手册只定义**怎么测、怎么记**。基线数值必须在具备真实语料、embedding/Qdrant 与模型密钥的环境里跑出来，
> 本文不预填任何虚构数字。

---

## 1. 前置条件

1. 基础设施：MySQL / MongoDB / Redis / Nacos；hybrid 评测另需 embedding 上游与 Qdrant。
2. 五个服务已启动（网关 `:8080`），`GET /health` 正常。
3. free-knowledge 配置：
   - `KNOWLEDGE_INTERNAL_TOKEN` 已设置（free-ai 的 `KNOWLEDGE_INTERNAL_TOKEN` 必须相同）；
   - `KNOWLEDGE_EMBEDDING_ENABLED=true` + `KNOWLEDGE_EMBEDDING_BASE_URL/API_KEY`；
   - `QDRANT_ENABLED=true` + `QDRANT_URL/API_KEY`；
   - 两处 yml（`src/main/resources/application.yml` 与 `docs/nacos/free-knowledge.yml`）一致。
4. free-ai 配置：`AI_API_KEY`、`ai.knowledge.internal-token`、`ai.validation.*`。
5. 语料：运行 `node docs/eval/run-p1-eval.mjs --modes=keyword,hybrid`。脚本会自动导入
   `docs/eval/p1-corpus-fixtures.mjs` 中的 20 份合成语料（标题 / 章节标题已对齐
   `expectedHeadings`）、调用 `embedding/rebuild`，再逐条检索并输出
   `docs/eval/p1-baseline-results.json`。已有语料默认复用；要重建语料加 `--purge`。
   - 也可以手工 `POST /api/knowledge/documents/import` 导入真实文档；真实语料措辞不同时，
     先调整评测集的判定词，**不要**为了通过评测改检索实现。
6. 页面资源 fixture：按 `fixtures` 在 free-page 创建数据源 / 字典 / 变量；
   组件 type 以 `GET /api/components/catalog` 为准，必要时替换样例中的 `expectedComponents`。

---

## 2. 检索评测（recall@5 / 章节匹配率）

### 2.1 调用

统一走网关（需要登录态）：

```http
POST {baseURL}/api/knowledge/search
Content-Type: application/json
Authorization: Bearer <accessToken>

{
  "query": "中长期交易的成交电量口径是什么？",
  "mode": "keyword",
  "page": 1,
  "pageSize": 5
}
```

- 评测统一 `pageSize=5`（即 top5）；`filters` 原样放进请求体。
- `mode=hybrid` 的查询额外记录响应里的 `vectorUsed` / `fallback` / `mode`。
- 建议先用 `embedding/status` 确认 `embedded/total`，再开始 hybrid。

### 2.2 判定

对每条查询：

1. 取响应 `data.list[0..4]` 的 `documentTitle` 与 `headingPath`。
2. 若某个 chunk 的 `documentTitle` 包含任一 `expectedDocuments`，且
   `headingPath` 包含任一 `expectedHeadings`（`expectedHeadings` 为空时只看文档）→ 该 chunk 相关。
3. `recall@5 = 1` 当且仅当 top5 中存在至少 1 个相关 chunk。
4. `sectionMatch = 1` 当且仅当**第一个**相关 chunk 的 `headingPath` 命中判定词。

汇总：

```text
recall@5         = Σ recall@5(单条) / 30
sectionMatchRate = Σ sectionMatch(单条) / 30
fallbackRate     = fallback=true 的查询数 / hybrid 查询数
```

### 2.3 降级与幂等（B 阶段验收项，一起记录）

- 停掉 Qdrant 后重放所有 `mode=hybrid` 查询：响应应为 `code=0`、`mode=keyword`、
  `vectorUsed=false`、`fallback=true`，前端无 5000。
- 对同一文档重复执行 `embedding/rebuild`（不带 `force`）：已 embedded 且模型/维度一致的 chunk 跳过；
  Qdrant point 数不增长。

2026-11-06 实测：停掉 Qdrant 后单条 hybrid 查询返回 `mode=keyword`、`vectorUsed=false`、
`fallback=true`，`code=0`；重复 rebuild 返回 `scanned=0`、`message=没有待向量化的切块`。

### 2.4 记录表

| 查询 ID | 类别 | mode | fallback | top5 相关数 | recall@5 | sectionMatch | 耗时 ms | total | 备注 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| R01 | 指标口径 | keyword | – |  |  |  |  |  |  |
| … |  |  |  |  |  |  |  |  |  |
| R30 | 发布流程 | keyword | – |  |  |  |  |  |  |

汇总：`recall@5 = ___`、`sectionMatchRate = ___`、`fallbackRate = ___`（hybrid 子集）。

---

## 3. 页面评测（Plan → 确认 → 生成）

可一键执行：`node docs/eval/run-p1-page-eval.mjs`（默认直连 8083，20 条全部跑；`--limit=3` 可先试跑，
`--only=G01,G02` 选样例），结果写 `docs/eval/p1-page-baseline-results.json`。脚本会真实消耗模型配额。

每条样例执行一遍，建议固定同一模型与同一份组件目录，避免跨环境漂移。

> `p1-page-golden-samples.json` 里的 `expectedComponents` 是**抽象组件名**（如 MetricCard / DataTable /
> DateRangePicker / Container），与当前组件目录的实际 type（DataCard / TablePro / DatePickerRange /
> PageContainer）不同。自动脚本只把「生成结果里出现的 type」与期望名做字面比对，因此
> `missingExpectedComponents` 会偏高；人工复核请按实际目录映射，必要时用
> `GET /api/components/catalog` 的结果替换样例中的期望值。

### 3.1 步骤

1. **Plan**：`POST /api/ai/page/plan`
   ```json
   {
     "message": "<sample.prompt>",
     "context": {
       "pageId": "<测试页 ID>",
       "componentCatalog": "<可选；不传则由 free-knowledge 补齐>",
       "locale": "zh-CN"
     }
   }
   ```
   记录：`code`、`planId`、`warnings`、`mode/vectorUsed/fallback`、耗时、`sections` 是否包含
   组件类型/数据绑定/引用。
2. **确认**：把 `plan` 原样（或人工编辑后）提交 `POST /api/ai/page/plan/confirm`。
3. **生成**：`POST /api/ai/page/generate`，请求体 `{"planId":"...","pageId":"...","pageSchema":{...}}`，
   按 SSE 解析到 `done`。记录：
   - `done.result.validated` / `validationErrors` / `validation.catalogCoverage`；
   - `done.result.repairRounds`；
   - `done.truncated`；
   - `usage.totalTokens`、`durationMs`、首字节时间；
   - `done.result.warnings`。
4. **人工复核**：组件类型、指标卡数量、图表类型、筛选条件是否符合需求；
   `modify` 类样例还要检查无关区域是否保持不变。

### 3.2 通过标准（来自设计文档 §10 C）

- `validation.errors == 0` 且 `validated == true` 的样例比例 **≥ 90%**；
- 数据源 / 字典 / 变量 / 模块引用 **100% 存在**（无 `MISSING_RESOURCE`）；
- `repairRounds <= 1`；
- `truncated == false`；
- 端到端 P95 **< 150s**（Plan + 生成，不含人工确认时间）。

### 3.3 记录表

| 样例 | Plan code | Plan 耗时 | warnings 数 | 生成 validated | errors 数 | catalogCoverage | repairRounds | truncated | 生成耗时 | totalTokens | P95 达标 | 人工复核 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| G01 |  |  |  |  |  |  |  |  |  |  |  |  |
| … |  |  |  |  |  |  |  |  |  |  |  |  |
| G20 |  |  |  |  |  |  |  |  |  |  |  |  |

汇总：

```text
校验通过率       = validated 且 errors=0 的样例数 / 20
资源引用通过率   = 无 MISSING_RESOURCE 的样例数 / 20
平均修复轮数     = Σ repairRounds / 20
端到端 P50 / P95 = ___ / ___
平均 totalTokens = ___
```

### 3.4 异常场景（至少各跑一次）

| 场景 | 操作 | 期望 |
| --- | --- | --- |
| 知识检索不可用 | 置空 free-ai `ai.knowledge.internal-token` 或停 free-knowledge | Plan 仍返回，`warnings` 提示不含引用 |
| 组件目录不可用 | 停 free-knowledge 且前端不传 catalog | Plan/生成仍成功，warnings 提示目录未确认 |
| free-page 不可达 | 停 free-page | 校验降级为 `RESOURCE_UNREACHABLE` warning，不把结果判死 |
| 上游超时 | 使用慢模型或人为限流 | SSE `error(1200, retryable=true)`，不发 `done` |
| 截断 | 让模型输出超过 `max_tokens` | `truncated=true`，不自动修复、不自动应用 |
| 草稿越权 | 用用户 B 的 token 读用户 A 的 planId | `1100 规划草稿不存在` |
| 草稿过期 | 将 `expiresAt` 改为过去时间 | TTL 清理后按不存在处理 |

---

## 4. 收尾

- 把汇总数字补进本手册或设计文档 §12 的基线表（注明模型、语料版本、embedding 模型/维度、日期）。
- 重新导出 OpenAPI：服务启动后执行 `docs/openapi/export.sh`，确认新增
  `/api/ai/page/*`、`AI 页面规划` 分组与 `ValidationResult` schema 已包含。
- 前端按 `docs/AI前端对接文档.md` §4.6 / §7.6 接入 Plan 流程与校验错误码；
  改造范围与自测清单见 `docs/P1前端配合说明.md`。

### 基线记录

| 日期 | 模型 | 语料版本 | embedding | recall@5 | sectionMatchRate | 页面校验通过率 | 资源引用通过率 | 平均修复轮数 | P50 / P95 | 平均 tokens |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 2026-11-06 | —（检索不涉及 LLM） | `p1-corpus-fixtures.mjs`，20 份合成文档 / 100 切块 | bge-m3 (1024)，Ollama CPU | keyword 1.00 / hybrid 1.00 | keyword 1.00 / hybrid 1.00 | 待跑 | 待跑 | 待跑 | keyword 15 / 26ms；hybrid 261 / 326ms | —（检索不产生 token） |

⚠️ **解读限制**：该轮语料是按 `expectedHeadings` 反向合成的，关键词几乎与查询同形，
recall@5 = 1.0 只证明「导入 → 切块 → 向量化 → 检索 → 判定」链路与延迟可用，
**不代表真实需求文档上的泛化效果**。真实语料基线需要用客户文档重跑，并单独记录语料版本。

页面基线（G01–G20）尚未执行，表格保持空白；执行后把汇总数字补进本表。
