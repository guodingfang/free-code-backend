# 后端确认答复（对 `后端待确认清单.md` 16 项）

> 对前端 2026-11-19 清单的逐项答复。**每条都对着代码或运行中的服务核实过**，不是按设计意图推断。
> 核实方式标注为：`[代码]` 读实现、`[实测]` 调运行中的服务、`[配置]` 读 yml。
> 最后更新：2026-11-19

---

## 0. 先看这几条（与清单结论不同的）

| # | 前端理解 | 实际 | 影响 |
| --- | --- | --- | --- |
| 1 | 网关可能 60s 截断 | knowledge 路由原本**没有显式超时**（默认不限）；本轮已显式设为 **600s** | 无需前端改，重启网关后生效 |
| 2 | 锁粒度不明 | **单次请求**持有，每批返回即释放 | 前端自动续扫**不会**撞 1103，逻辑不用改 |
| 3 | 客户端断开可能中断 | **会继续跑完**（同步 Controller，Tomcat 线程内执行，断开不打断已运行线程） | 「请保持弹窗打开」的说法不准确，见 §3 |
| 12 | `summary.warnings` | **分 kind 而异**：`plan` 有 `summary.warnings`；`page_draft` 只有 `summary.warningCount`，明细在 `artifacts.validation.warnings` | 前端按 kind 读，否则 `page_draft` 拿不到明细 |
| 14 | `run.failed` 不带 `steps` | **已带完整 run**（含 `steps`），结构 `{code,message,data:{...run, runId}}` | 若前端读 `data.steps` 会拿不到——run 在 **`data.data`** |

**另外发现一个会误导联调的环境问题**，见文末 §17：Nacos 里有**两个** free-knowledge 实例，配置不一致，约一半请求会落到没有语雀配置的那台。表现是「语雀功能时好时坏」。这不是代码问题，但会让前端误判。

---

## 一、P0

### 1. `/api/knowledge/**` 的网关读超时 → **600s（本轮已显式配置）**

**核实** `[代码]` `free-gateway/.../config/RouteConfig.java`：

改动前，三条路由的超时是：

| 路由 | 改动前 | 改动后 |
| --- | --- | --- |
| `/api/ai/**` | `response-timeout: 240_000` | 不变 |
| `/api/agent/**` | `response-timeout: agentResponseTimeoutMs`（默认 600000） | 不变 |
| `/api/knowledge/**` | **无 metadata** | **`knowledge.response-timeout-ms`（默认 600000）** |

**改动前不代表会被截断**：`[配置]` free-gateway 的 `application.yml` 里没有 `spring.cloud.gateway.httpclient.response-timeout` 全局项，Spring Cloud Gateway 未配置时对响应时长不设限。但它依赖「没人加全局配置」这个前提，且 Netty 层的默认值不是契约。

**本轮已改**：给 knowledge 路由加显式 `response-timeout`，默认 600000ms，可用 `knowledge.response-timeout-ms` 调整。与 Agent 同宽。

**前端可放心**：`timeout: 900_000` 保持即可；服务端上限 600s（10 分钟）。
> 若单批要跑更久，把 `KNOWLEDGE_YUQUE_MAX_DOCS` 与网关 `knowledge.response-timeout-ms` 一起调大。

**需要做的**：重启 [free-gateway](D:\work\fx-project\free\free-code\free-gateway) 使新配置生效（当前运行中的 8080 还是旧代码，行为等同于「不限」，不会立刻坏）。

**前置 Nginx/SLB**：本机无代理，直连 8080。上生产若加了 Nginx，需自行把 `proxy_read_timeout` 放到 ≥600s，这一层后端管不到。

---

### 2. 分批续扫会不会撞 1103 → **不会，锁是「单次请求」粒度**

**核实** `[代码]` `YuqueSyncServiceImpl.sync()`：

```
acquireLock(namespace)      ← 方法入口
try { ...整批处理... }
finally { releaseLock(...) } ← 方法返回前释放
```

锁 key 是 `knowledge:yuque:sync:{namespace}`，TTL 由 `knowledge.yuque.sync-lock-ttl`（默认 30 分钟）控制。

**结论 = 前端设想的 A**：每批 `sync` 返回时立即释放，前端串行 `await` 续扫不会拿到 1103。

1103 只会在**同一 namespace 真有两批并发**时出现（比如用户手快点了两次、或两个标签页）。

**前端逻辑不用改。**

---

## 二、P1

### 3. 客户端断开（关弹窗/浏览器）后同步还在跑吗 → **会继续跑完**

**核实** `[代码]` `DocumentController.syncYuque` 是普通同步 Controller 方法，没有 `SseEmitter` / `@Async` / `DeferredResult`。

含义：
- 业务逻辑在 Tomcat 请求线程内同步执行；
- 客户端断开只影响「响应写回失败」，**不会中断已在线程里跑的逻辑**；
- 所以关掉弹窗/浏览器后，服务端仍会把这一批跑完、入库、写 `rq_job`。

**但结果前端收不到了** —— 只能去任务中心按 `jobType=yuque_sync` 看。

**建议前端改文案**：

> 原来：「请保持弹窗打开，不要重复点击」
> 改为：「同步在服务端继续执行，可关闭页面，稍后到任务记录查看进度」

**注意**：这不是「后台任务」，只是「不被打断」。所以：
- 关掉后无法取消（见 §8）
- 关掉后前端无法拿到本批的 `created/skipped` 明细，只能看任务记录

---

### 4. 分批时 `total` 是否恒定 → **恒定**

**核实** `[代码]` `YuqueSyncServiceImpl`：

```java
int scannedTotal = targets.size();   // 子树内文档总数，与 start/limit 无关
...
vo.setScanned(slice.size());         // 本次处理数
vo.setTotal(scannedTotal);           // 恒定
```

`targets` 来自「子树范围内、catalog 中存在的 DOC 节点」，是按整棵子树算的，不随 `start` 变化。

**结论**：每批 `total` 都相同。前端「已处理 N / 共 M」的分母正确。

**唯一例外**：两批之间语雀侧增删了文档，`total` 会变。这是数据源变动，不是分批导致。

---

### 5. `skips` / `errors` 是每批 50 还是整轮累计 → **每批 50**

**核实** `[代码]`：`skips` / `errors` 是 `sync()` 方法内的局部 `ArrayList`，每次调用重新创建；`addDetail` 判断的是「本列表 size < 50」。

**结论**：**单批上限 50**，跨批不累计、不共享。`detailsTruncated` 也是「本批是否被截断」。

**前端「单批 50、跨批累加、最多保留 100 条」的实现是对的。**

**注意**：因为是每批独立，同一篇文档不会在两批里重复出现（`start` 是全局偏移），所以累加不会重复。

---

### 6. 归档功能实际不可用 → **确认不可用，本轮不修**

**核实** `[代码]` 归档判定：

```java
if (archiveMissing && start == 0 && failed == 0 && !truncated) {
    archived = documentService.archiveDocumentsExcept(...);
}
```

分批续扫必然 `start>0` 或 `truncated=true`，所以**永远不触发**。「新能源」子树 374 篇 > 默认上限 200，默认配置下确实不可用。

**本轮决定：不修代码，保持「前端不暴露 `archiveMissing`」**。理由：
- 改成「最后一批触发归档」需要服务端跨请求记住本轮 `seenDocumentIds`（Redis 或 DB），是独立工作量，且要处理「中途放弃」「并发两轮」等边界；
- 语雀侧删文档频率低，人工删的成本可接受。

**给前端的替代方案**（如果产品坚持要）：把 `KNOWLEDGE_YUQUE_MAX_DOCS` 调到 ≥ 文档总数（如 400），前端一次发 `limit=400`。此时 `start=0 && !truncated && failed=0` 成立，归档生效。**前提是 §1 的 600s 超时够用**（374 篇一次约 6 分钟，在 10 分钟内）。

**结论**：`archiveMissing` 继续隐藏；`archived===0` 不提示任何归档文案（前端已正确）。

---

### 7. `source_slug` 缺列 → **不排进本轮**

**核实** `[代码]` `rq_document` 表无 `source_slug` 列；`DocumentVO` 也没有 `sourceSlug`。

当前设计：`sourceRef = docId`（稳定），`sourceSpace = namespace`。拼原文 URL 需 slug：`https://{baseUrl}/{namespace}/{slug}`。

**不加的理由**：
- 需要 DB 迁移 + VO/Converter 改动 + 回填历史 349 篇；
- 首页价值是「跳原文」，可以先让用户从语雀侧找。

**本轮结论**：**不加**。前端维持「来源列只展示不跳转」。

**如果要做，后端的最小实现**（供排期参考）：加列 `source_slug varchar(128)`，`YuqueSyncService`/`importYuqueDoc` 写入 `doc.slug()`，`DocumentVO` 补 `sourceUrl`（由后端拼，域名不下发给前端拼）。

---

### 10. 三个列表的 `pageSize` 上限 → **200 / 100 / 100，且都是静默截断**

**核实** `[代码]` 三处都是 `Math.min(Math.max(pageSize,1), 上限)`，**超限不报错，静默压到上限**：

| 接口 | 上限 | 默认 | 代码位置 |
| --- | --- | --- | --- |
| `POST /documents/chunks` | **200** | 20 | `DocumentServiceImpl#listChunks` L483 |
| `POST /documents/versions` | **100** | 20 | `DocumentServiceImpl#listVersions` L499 |
| `POST /metrics/suggestions/list` | **100** | 20 | `MetricSuggestionServiceImpl#list` L62 |

**前端开的 20/50/100 三个值都安全**，不需要按接口分别限制。

**⚠️ 但要额外注意一个接口**：`POST /api/knowledge/search` 的 `MAX_PAGE_SIZE = 50`（`SearchServiceImpl` L60）。前端如果给检索页也开了 100 的选项，会**静默只返回 50 条**，但 `total` 仍是大数，表现为「翻不到后面」。检索页请把选项限制在 ≤50。

**建议后端后续统一**：把静默截断改成「超限返回 1001」或至少回一个 `appliedPageSize` 字段。当前不改，先让前端按上表配。

---

### 11. 切块 / 待建指标的 `total` 口径 → **都受筛选条件影响**

**核实** `[代码]`：

- `listChunks`：`total` 来自同一个 `selectPage`，条件是 `documentId + version` → **受 `version` 过滤** ✅
  （切块页签切版本时 `total` 会跟着变，符合前端需求）
- `MetricSuggestionServiceImpl#list`：`total` 来自同一个 `selectPage`，条件是 `status + documentId + keyword` → **受 `status` 过滤** ✅

**结论**：前端用 `total` 算总页数是对的，不会出现「显示 104 条但第 6 页空」。

---

### 12. `warnings` 的字段位置 → **分 kind 而异，前端文档 §13 需要更正**

**核实** `[代码]` `free_agent/agent/service.py` 的 `_page_summary` 与 `graph.py` 的 `_summarize_plan`：

| kind | warnings 在哪 |
| --- | --- |
| `plan` | **`result.agent.summary.warnings`**（数组，plan 的 warnings 原样透传） |
| `page_draft` | **`result.agent.artifacts.validation.warnings`**（数组）；`summary` 里只有 `warningCount`（数字） |
| `page_modify` | 同 `page_draft` |

**重要**：**不会出现「同一批警告两处都有」** —— `page_draft` 的 `summary` 里没有 `warnings` 数组，只有计数。

**前端要改**：不能统一按 `summary.warnings` 读。建议：

```ts
function readWarnings(agent) {
  const summary = agent.summary ?? {}
  const artifacts = agent.artifacts ?? {}
  if (Array.isArray(summary.warnings)) return summary.warnings      // kind=plan
  if (Array.isArray(artifacts.validation?.warnings)) return artifacts.validation.warnings  // page_draft / page_modify
  return []
}
```

---

### 13. `components` / `metrics` 的 `total` 口径 → **没有 artifacts 明细可对比，只有 summary.total**

**核实** `[代码]` `service.py` `_build_result`：

```python
elif "list_components" in tools:
    kind = "components"
    summary = {"total": result.get("total")}   # 不写 artifacts
```

同样的 `metrics` 也只写 `summary = {"total": ...}`。

**结论**：`artifacts` 里**没有** `components` / `metrics` 数组。前端设想的「`summary.total` vs `artifacts.components.length`」不会出现，**只有 `summary.total` 一个来源**。

`total` 是 free-page 分页接口返回的全量总数，`list` 只是当前页。

**前端按 `summary.total` 展示即可。** 如果以后想要明细，后端需要在 artifacts 里加（当前没有）。

---

## 三、P2

### 8. 同步无法取消 → **确认限制存在，不改**

**核实** `[代码]` `/yuque/sync` 是同步接口，没有 `runId`，也没有注册取消句柄（对比 Agent 的 `run_registry`）。

前端**只能**：禁用按钮 + 阻塞提示。等它跑完。

**中长期方案**（与 §3 一起做才有意义）：把同步改成「提交后台任务 + 轮询进度」。这会同时解决：
- 可取消
- 关页面不影响、进度可查
- 归档可在任务内部跨批累计 `seenDocumentIds`（顺带修 §6）

这是一次结构性改造，不在本轮。

---

### 9. 「非默认 namespace + slug」→ **后端已支持，前端只需加输入框**

**核实** `[代码]` `YuqueImportDTO` 有独立的 `namespace` 字段，`importOne` 的逻辑是：

```java
if (docUrl != null) { namespace/slug 都取自 URL，覆盖请求字段 }
else { namespace = dto.namespace ?? 配置默认值; slug = dto.slug }
```

请求契约**允许** `{ slug, namespace }` 且不需要 `docUrl`。`docUrl` 只是「知道 URL 时更方便」的捷径。

**是否要加 UI**：由产品判断。后端无需改动。如果你们确实遇到「知道 slug 但拿不到 URL」，直接传两个字段即可。

---

### 14. `run.failed` 是否下发完整 Run → **已下发，含 `steps`**

**核实** `[代码]` `runs.py`：

```python
failed = last.model_dump()          # 完整 AgentRun，含 steps
failed["runId"] = last.id
yield {"event": "run.failed",
       "data": _sse_data(fail_data(1200, last.error or "Agent 执行失败", failed))}
```

`fail_data(code, message, data)` 返回 `{"code":…, "message":…, "data": <failed>}`。

所以 SSE 帧是：

```
event: run.failed
data: {"code":1200,"message":"<error>","data":{"id":...,"runId":...,"steps":[...],...}}
```

**与 `run.completed` 结构完全一致**（那边是 `ok(run.model_dump())`，run 也在 `data.data`）。

**如果前端拿不到 steps，最可能是读了 `payload.data.steps`** —— 实际是 **`payload.data.data.steps`**。请检查解析路径。

**结论**：后端不需要改；前端不用再发 `GET /runs/{id}`。但**详情请求仍建议保留**作为兜底（SSE 帧丢失时）。

---

### 15. 会话重命名 / 删除 → **已实现（2026-11-20），并额外补了归档与分组**

**当时的核实** `[代码]` 端点只有 list / detail，`AgentConversation.title` 只在 create 时写入。

**现在已补齐 9 个端点**（全部 `POST`、id 放 body、沿用 `{code,message,data}` 信封）：

```text
POST /conversations/rename              重命名（不改 updated_at，避免列表跳动）
POST /conversations/archive             归档 / 取消归档
POST /conversations/move                移到分组 / 移回未分组（groupId: null）
POST /conversations/delete              软删（打标记，数据保留；幂等）
POST /conversation-groups/create        新建分组（同名 1001，每用户上限 50）
POST /conversation-groups/list          分组列表（按 sort_order 升序）
POST /conversation-groups/update        分组改名
POST /conversation-groups/reorder       分组排序
POST /conversation-groups/delete        删分组（其下会话回到未分组，不删会话）
```

`AgentConversation` 新增 4 个字段：`archived` / `deleted` / `deleted_at` / `group_id`，
全部带默认值 → **存量会话无需迁移**。列表新增 `groupId` / `includeArchived` 两个过滤参数，
**先过滤再分页**（`total` 是过滤后的数量）。

验收：`services/agent/tests/test_conversation_management.py` 11 个单测 +
`scripts/check-conversation-management.py` 22 项线上断言，全过。
细节见 `docs/Agent前端对接-完整版.md` §8.7。

---

### 16. 不调 `approve` 是否有页面副作用 → **没有。确认前端前提成立**

**核实** `[代码]` `service.py`：

- `run()` / `stream()`（创建 run、生成草稿）**只调 free-ai 的 plan/confirm/generate**，结果放 `run.result`，**完全不碰 free-page**；
- `approve()` 才是写页面：`pageId` 存在 → `update_page()`；不存在 → `create_page()` + `update_page()`；
- `publish()` → `publish_page()`。

**结论**：**不调 `approve` / `publish`，Run 完成后不产生任何页面写入。** 前端「应用到画布 + 编辑器保存/发布」的单一路径成立。

**补充**：`approve` 里有乐观锁——若 `run.base_version` 与页面当前 `version` 不一致，会报「页面已被修改，请刷新后重试」。这条只在调 approve 时才触发，前端走自己的保存路径不受影响。

---

## 四、命名统一建议

同意长期统一，但**本轮不动**（改字段名要同时改前后端，收益不抵风险）。

已确认前端「不共用 case 分支」的做法正确。补一条后端的约束：**新代码不要再发明新码段**，外部数据源统一用 `1205/1206` 这个「不可用 / 上游失败」对（OCR 已占用 1203/1204，不得复用）。

---

## 五、本轮后端已改的内容

| 改动 | 文件 | 生效条件 |
| --- | --- | --- |
| knowledge 路由显式 `response-timeout=600000` | [RouteConfig.java](D:\work\fx-project\free\free-code\free-gateway\src\main\java\com\free\gateway\config\RouteConfig.java) | **重启 free-gateway** |

其余 15 项均为「确认现状 + 前端调整读取方式」，后端不改。

---

## 六、⚠️ 一个会误导联调的环境问题（请务必知道）

核实 §1 时发现：**Nacos 里 free-knowledge 注册了两个实例，配置不同**。

```
172.24.32.1:8094   healthy=true   ← 11:44 由另一路会话启动，只配了 OCR，没配语雀、没配 internal token
172.24.32.1:8084   healthy=true   ← IDEA 启动，配了语雀 + internal token
```

网关与 free-ai 用 LoadBalancer **轮询**，所以约 **50% 的请求会落到 8094**：

| 现象 | 原因 |
| --- | --- |
| `yuque/status` 时好时坏（`enabled:false` vs `true`） | 轮询到 8094 |
| AI 生成页面「有时完全不引语雀需求」 | free-ai 调 8094 的 `/internal/knowledge/retrieve` → 1002 → 降级为无引用 |
| `GET /documents/list` 数据看起来一致 | 两个实例连同一个 MySQL/Mongo，数据相同 |

**这不是代码 bug，是部署态冲突。** 但它会让「功能时好时坏」，很容易被误判成后端回归。

**建议**（二选一）：
1. **只保留一个 free-knowledge 实例**（推荐）：停掉 8094，或让启动 8094 的那一路改端口且不注册 Nacos；
2. 如果必须多实例：**配置必须一致**（把语雀与 `KNOWLEDGE_INTERNAL_TOKEN` 写进共享的 Nacos 配置，而不是各自用环境变量）。

我**没有停 8094** —— 它是另一个会话正在用的 OCR 测试实例，不属于本次改动范围。请你们协调后决定保留哪个。
