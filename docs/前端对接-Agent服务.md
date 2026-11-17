# 前端对接：Agent 服务

> 范围：`free-agent` 与 Gateway `/api/agent/**`。  
> 所有请求经 `free-gateway:8080`，前端不直连 `free-agent:8085`。  
> 所有接口必须带用户 JWT。  
> 最后更新：2026-11-17

---

## 1. 接入前须知

```text
前端 → Gateway:8080
     → /api/agent/** → free-agent:8085
     → free-agent 带用户 JWT 调 Java
```

请求头：

```http
Authorization: Bearer <accessToken>
Content-Type: application/json
```

⚠️ **不要自己发 `X-User-Id`**。身份由网关校验 JWT 后注入，客户端发的同名头会被剥离。
Agent 服务只信任网关注入的值。

所有 `/api/agent/**` 的 JSON 响应统一为：

```json
{ "code": 0, "message": "ok", "data": {} }
```

SSE 的每个 `data` 也使用同一信封。

业务成败优先看 `code`，不要只看 HTTP 状态码。

### 耗时预期

Agent 是异步长任务，**建议优先使用 SSE**；普通 `POST /runs` 可能因前端/网关超时被中断。

| 步骤 | 典型耗时 |
|---|---|
| `plan_page` | 15–25 秒 |
| `confirm_plan` | < 1 秒 |
| `generate_page` | 60–120 秒 |
| `modify_page` | 20–60 秒 |

上游瞬时故障时后端会自动重试 **1 次**（仅 plan / confirm / modify），因此单个 step
最坏可能翻倍。SSE 空闲超时请设为 **≥ 240 秒**，并靠 `ping` 事件续期（见 §6）。

### 能力边界一句话

```text
Python 只做编排与状态；权限、ACL、数据、写页面都在 Java。
```

### 本文档近期变更（2026-11-17）

如果你已经接过上一版，只需关注这些：

| 变更 | 影响 | 章节 |
|---|---|---|
| SSE 新增 `ping` 事件（15s） | **必须处理**，否则长任务被判断线 | §6 |
| `run.completed` 直接给完整 Run | 可省一次 `GET /runs/{id}` | §6 |
| 会话消息新增 `kind` / `summary` / `run_status` | 历史气泡可直接渲染 | §17 |
| 会话详情新增 `last_run_status` | 可预判是否轮询 | §17 |
| `kind` 新增 `page_modify` | 修改结果也要能"应用到画布" | §18 |
| `page_modify` 无 `validation`，有 `diff` | 不要显示"校验通过" | §18 |
| 引用新增 `snippet` / `headingPath` / `documentId` | 引用行不再空白 | §23 |
| `pageId` 无命中时回退全库检索 | `warnings` 会出现新文案，必须展示 | §23 |
| 生成结果为空判 `failed` | 不再出现"成功但空白" | §21 |
| 断开/取消/崩溃有明确终态 | 不再永远 `running` | §7 |
| 上游瞬时故障自动重试 1 次 | step 耗时可翻倍，`detail` 有标记 | §8、§20 |
| 身份改为信任网关注入头 | **前端不用改**，仍只发 `Authorization` | §1 |

---

## 2. 接口总览

| 方法 | 路径 | 用途 |
|---|---|---|
| POST | `/api/agent/conversations` | 新建会话 |
| POST | `/api/agent/conversations/list` | 会话列表 |
| GET | `/api/agent/conversations/{id}` | 会话详情与消息 |
| POST | `/api/agent/runs` | 同步执行一次 Agent |
| GET | `/api/agent/runs/{id}` | 查询 Run 状态/步骤/结果 |
| POST | `/api/agent/runs/list` | 查询当前用户 Run 历史 |
| POST | `/api/agent/stream` | SSE 实时执行 |
| POST | `/api/agent/runs/{id}/approve` | 确认并保存页面草稿 |
| POST | `/api/agent/runs/{id}/publish` | 发布已保存页面 |
| POST | `/api/agent/runs/{id}/cancel` | 取消正在运行的 SSE |

---

## 3. 创建 Run

```http
POST /api/agent/runs
```

请求（**只有 `goal` 必填**，其余全部可选）：

```json
{
  "goal": "规划并生成一个营收总览页面",
  "pageId": "2103034169192497154",
  "pageSchema": { "elements": [], "elementsMap": {} },
  "baseVersion": 14,
  "mode": "auto",
  "conversationId": "可选，会话 ID"
}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `goal` | 是 | 1–4000 字符 |
| `pageId` | 否 | 当前页面；有则先读页面，并把 Schema 作为生成上下文 |
| `pageSchema` | 否 | 编辑器**未保存**的 Schema；首轮传一次即可 |
| `baseVersion` | 否 | 仅 `approve` 时用于版本冲突校验，`/runs` 与 `/stream` 不校验 |
| `mode` | 否 | `auto`（默认）/ `create` / `modify`，见 §22 |
| `conversationId` | 否 | 有则启用多轮上下文，见 §17 |

`pageId` 可选：

```text
有 pageId → 先读取当前页面，并把当前 Schema 作为生成上下文
无 pageId → 根据 goal 从零路由
```

`conversationId` 可选：

```text
有 → 使用该会话的历史消息和上一轮 PageSchema
无 → 独立 Run，不保留多轮上下文
```

返回标准信封：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "id": "uuid",
    "user_id": "1",
    "conversation_id": null,
    "goal": "...",
    "page_id": null,
    "base_version": null,
    "status": "succeeded",
    "steps": [
      {
        "index": 1,
        "tool": "plan_page",
        "status": "succeeded",
        "detail": null,
        "latency_ms": 18800
      }
    ],
    "result": {
      "agent": { "kind": "plan", "summary": {}, "artifacts": {} }
    },
    "answer": "...",
    "approval_required": false,
    "saved_page_id": null,
    "published": false,
    "created_at": "2026-11-16T03:00:21.078242+00:00",
    "error": null
  }
}
```

注意：

- 字段是 **snake_case**；
- `user_id` 来自网关注入的 `X-User-Id`；
- `created_at` 是 ISO 8601 UTC，显示时请转北京时间；
- `GET /runs/{id}` 只能查当前用户自己的 Run，越权返回 404；
- `result` 有稳定契约：`result.agent.{kind, summary, artifacts}`，见 §18；
- 带 `pageId` 时，后端会把当前页面 Schema 传给生成器，`approve` 会更新该页面。

---

## 4. 查询 Run

```http
GET /api/agent/runs/{id}
```

用于：

- SSE 断开后对账；
- 轮询进度；
- 打开历史某一轮的完整结果（含 `artifacts`）。

Run 持久化在 Redis，TTL 30 天。

返回**完整** AgentRun（与 `run.completed` 同构，含 `steps` 与 `result.artifacts`）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "id": "uuid",
    "status": "succeeded",
    "steps": [],
    "result": { "agent": { "kind": "page_draft", "summary": {}, "artifacts": { "schema": {} } } }
  }
}
```

⚠️ 读取时会顺带对账：若状态是 `running` 但进程已无该任务且超过 10 分钟，
会被改成 `failed`（`error=运行中断…`）。所以不会无限 `running`。

---

## 5. Run 历史

```http
POST /api/agent/runs/list
```

请求：

```json
{
  "page": 1,
  "pageSize": 20,
  "status": "succeeded"
}
```

`status` 可选：

```text
running / succeeded / failed / cancelled
```

返回标准信封：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "list": [
      {
        "id": "uuid",
        "status": "succeeded",
        "result": {
          "agent": {
            "kind": "page_draft",
            "summary": { "pageName": "营收总览", "blockCount": 4 }
          }
        },
        "created_at": "2026-11-16T03:00:21.078242+00:00"
      }
    ],
    "total": 1,
    "page": 1,
    "pageSize": 20
  }
}
```

⚠️ 列表返回的是**瘦身版** `result`：

```text
只含 result.agent.kind 与 result.agent.summary
不含 artifacts（无 schema / plan 全文 / citations）
```

需要完整结果请调 `GET /runs/{id}`。

规则：

```text
只返回当前用户自己的 Run
按 created_at 倒序
保留 30 天
read 时会把卡死的 running 对账为 failed（见 §7）
```

前端可以做：

```text
历史列表
按状态筛选
点击查看 Run 详情
展示步骤/耗时/是否保存/是否发布
```

---

## 6. SSE

```http
POST /api/agent/stream
```

请求（与 `/runs` **完全同构**，只有 `goal` 必填）：

```json
{
  "goal": "规划并生成一个营收总览页面",
  "pageId": "2103034169192497154",
  "pageSchema": {},
  "baseVersion": 14,
  "mode": "auto",
  "conversationId": "可选"
}
```

字段语义与 §3 完全一致。多轮会话和多轮修改都走 `/stream`，**不需要改走 `POST /runs`**。

`pageId` 与 `/runs` 同义，可选：

```text
有 pageId → 读取当前页，并把当前 Schema 作为生成上下文
无 pageId → 从零生成
```

SSE 每个 `data` 也使用标准信封：

必须用 `fetch` + `ReadableStream`，**不能用 EventSource**：

```ts
const response = await fetch('/api/agent/stream', {
  method: 'POST',
  headers: {
    Authorization: `Bearer ${token}`,
    'Content-Type': 'application/json'
  },
  body: JSON.stringify({ goal, mode: 'auto' })
});

const reader = response.body!.getReader();
const decoder = new TextDecoder();
let buffer = '';

while (true) {
  const { done, value } = await reader.read();
  if (done) break;
  buffer += decoder.decode(value, { stream: true });

  const chunks = buffer.split('\n\n');
  buffer = chunks.pop() ?? '';

  for (const chunk of chunks) {
    const event = /^event:\s*(.+)$/m.exec(chunk)?.[1];
    const dataLine = /^data:\s*(.+)$/m.exec(chunk)?.[1];
    if (!event || !dataLine) continue;
    const data = JSON.parse(dataLine);
    // run.started / step.completed / ping / run.completed / run.failed
  }
}
```

⚠️ 必须处理 `ping`：每 15 秒一帧，用来续期空闲超时。忽略它会导致长任务被误判断线。

事件：

```text
run.started
step.completed
ping
run.completed
run.failed
```

`run.started`：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "runId": "uuid",
    "goal": "...",
    "conversationId": "uuid 或 null"
  }
}
```

`conversationId` 原样回传请求里的值；未传会话时为 `null`。

`step.completed`：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "index": 1,
    "tool": "plan_page",
    "status": "succeeded",
    "latency_ms": 18800
  }
}
```

`ping`：

```json
{ "code": 0, "message": "ok", "data": {} }
```

每 **15 秒**一帧，即使某个 step 长时间无输出也会持续发送。前端收到任何帧都应重置空闲计时器，
不要把它当成业务事件渲染。

`run.completed`：**直接下发完整 AgentRun**，包含 `steps` 与 `result`（含 `artifacts`），
前端无需再 `GET /runs/{id}`：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "id": "uuid",
    "status": "succeeded",
    "steps": [],
    "result": { "agent": { "kind": "page_draft", "summary": {}, "artifacts": {} } }
  }
}
```

`run.failed`：

```json
{
  "code": 1200,
  "message": "Agent 执行失败原因",
  "data": {
    "runId": "uuid",
    "id": "uuid",
    "status": "failed",
    "error": "..."
  }
}
```

`run.failed.data.runId` 与 `data.id` 都等于当前 Run ID；前端优先用 `runId`，取不到再回退到 `run.started` 的 runId。

前端解析建议：

```ts
const payload = JSON.parse(dataLine);
const eventData = payload.data;
```

即使 `code != 0`，也建议用 `GET /runs/{id}` 对账最终状态。

### 客户端断开与取消

SSE 连接断开（关弹框 / 切页 / abort）时，后端会把仍在运行的 Run 立即收尾，不会留下
`running` 僵尸：

| 触发方式 | status | error |
|---|---|---|
| 前端断开 SSE | `cancelled` | `客户端断开连接` |
| 调用 `POST /runs/{id}/cancel` | `cancelled` | `运行已取消` |
| Agent 进程崩溃 | `failed`（10 分钟后由读取触发） | `运行中断：服务重启或连接中断，请重新发起` |
| 业务/上游失败 | `failed` | 具体原因，非空 |

因此三种终态都可以直接展示，不需要额外兜底文案。

---

## 7. Run 状态

| status | 含义 |
|---|---|
| `running` | 执行中 |
| `succeeded` | 执行完成，且产物可用（见 §21） |
| `failed` | 执行失败，`error` 保证非空 |
| `cancelled` | 已取消或客户端断开 |

⚠️ `succeeded` 不等于已保存。

判断是否需要人工确认：

```ts
run.approval_required === true
```

只有 `succeeded` 且 `kind` 为 `page_draft` / `page_modify` 时才会是 `true`。
生成结果为空时后端会判 `failed` 并把 `approval_required` 置 `false`（见 §21）。

保存后：

```ts
run.saved_page_id !== null
run.approval_required === false
```

发布后：

```ts
run.published === true
```

### 轮询策略

```text
running   → 继续轮询（建议 1–2 秒一次，5 分钟上限）
succeeded → 停止
failed    → 停止，展示 run.error
cancelled → 停止
```

断流后调一次 `GET /runs/{id}` 对账即可，不会长期停在 `running`。

---

## 8. 步骤类型

| tool | 含义 |
|---|---|
| `get_page` | 查询页面 |
| `search_knowledge` | 知识检索 |
| `list_components` | 组件目录 |
| `list_metrics` | 指标定义 |
| `plan_page` | 生成 Plan |
| `confirm_plan` | 确认 Plan |
| `generate_page` | 生成 PageSchema 草稿（整页） |
| `modify_page` | 局部修改当前页面 |

前端按 `tool` 展示中文名称。

`detail` 可能带重试信息：

```text
null              → 一次成功
"重试 1 次后成功"  → 上游瞬时故障，已自动重试
"尝试 2 次"        → 重试后仍失败
```

---

## 9. 保存页面草稿

```http
POST /api/agent/runs/{id}/approve
```

请求：

```json
{
  "name": "营收总览草稿",
  "description": "Agent 生成",
  "pageId": null
}
```

语义：

```text
有 pageId：
  只更新该页面 Schema
  name / description 不生效
  不会重命名当前页面

无 pageId：
  新建页面
  name 必填，description 可选
  新建后再写入 Schema
```

前端如果显式选择了当前页面：

```json
{ "pageId": "2103034169192497154" }
```

即使运行开始时没有传 pageId，approve 也会更新这个页面。

返回标准信封：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "saved_page_id": "2122132733298397185",
    "approval_required": false
  }
}
```

⚠️ 更新当前页会覆盖该页工作副本 Schema，前端必须在 approve 前做二次确认。

若 Run 记录了 `baseVersion`，approve 会先比对当前页面版本：

```text
当前 version == run.base_version  → 允许写入
不一致                            → 400 / 1200，"页面已被修改，请刷新后重试"
```

不传 `baseVersion` 时跳过该校验（当前前端正是如此，安全）。

前端下一步：

- 跳转页面编辑器；
- 或调用页面详情/预览；
- 或继续发布。

> 当前前端不调 `approve`，写页面走「应用到画布」+ 编辑器顶栏保存。
> 不调 approve 时 Run 不会产生任何页面写入。

---

## 10. 发布页面

```http
POST /api/agent/runs/{id}/publish
```

请求：

```json
{ "env": "prod" }
```

前置条件：

```text
run.saved_page_id 不为空
```

返回标准信封：

```json
{
  "code": 0,
  "message": "ok",
  "data": { "published": true }
}
```

权限仍由 Java 校验：

```text
page:publish
```

失败时展示 Java 返回的 1003/1200 文案。

---

## 11. 取消

```http
POST /api/agent/runs/{id}/cancel
```

仅对 **SSE 正在运行**的 Run 有效。

行为：

```text
取消 asyncio task
Run 状态置为 cancelled
error = "运行已取消"
answer = "执行已中断：运行已取消"
```

普通 `POST /runs` 是同步请求，在返回前没有 runId，无法取消。

返回标准信封：

```json
{
  "code": 0,
  "message": "ok",
  "data": { "id": "uuid", "status": "cancelled" }
}
```

409 表示该 Run 已是终态，按"已结束"处理即可，不算失败。

---

## 12. 错误码

| HTTP | 业务 code | 场景 |
|---|---|---|
| 401 | 1002 | 缺少 Authorization / 无法识别用户身份 |
| 404 | 1100 | Run 或会话不存在，或不属于当前用户 |
| 409 | 1200 | 无可取消任务（已结束） |
| 400 | 1200 | 没有可保存 Schema / 未保存草稿 |
| 422 | 1001 | 请求体校验失败（如 `goal` 为空） |
| 200 | 1200 | 规划/生成上游失败（在 `error` 字段） |
| 200 | 1003 | Java 权限不足（在 `error` 字段） |
| 200 | 5000 | Java 工具内部错误（在 `error` 字段） |

前端必须读响应 body 的 `code/message`，不要只看 HTTP 状态码。

---

## 13. 推荐页面交互

```text
输入目标
→ 开始 SSE（带 conversationId，首轮带 pageSchema）
→ 展示步骤时间线（忽略 ping）
→ 完成后直接用 run.completed.data.result.agent
→ 展示 Plan / Schema 摘要 + warnings
→ 用户确认
→ 应用到画布（page_draft / page_modify 都支持）
→ 编辑器顶栏保存
```

按钮：

```text
开始
取消
应用到画布
（可选）确认保存 / 发布
查看页面
```

### 关键判断

```ts
const agent = run.result?.agent;
const canApply =
  run.status === 'succeeded' &&
  (agent?.kind === 'page_draft' || agent?.kind === 'page_modify') &&
  !!agent?.artifacts?.schema;

const showValidation = agent?.kind === 'page_draft';   // modify 没有验证结果
const showDiff = agent?.kind === 'page_modify';        // 有 diff
const mustShowWarnings = (agent?.summary?.warnings ?? []).length > 0;
```

---

## 14. 当前后端限制

- Agent 写页面必须经过 `approve`，不会自动保存；
- **不调 `approve` 时 Run 不会写页面**（只产草稿，无页面副作用）；
- free-ai 在生成/修改时会落自己的会话与 Plan 草稿（Mongo `free_ai`），不影响页面；
- 发布必须经过 `publish`；
- MCP 只读，不提供写页面；
- 身份只认网关注入的 `X-User-Id`；直连 8085 不带该头返回 401；
- Run 历史只返回当前用户，管理员暂不能看全部；
- Redis Run 保留 30 天；
- SSE 断线后没有续传，需要用 `GET /runs/{id}` 恢复；
- 取消只支持 SSE 活跃任务（同步 `POST /runs` 无 runId 可取消）；
- `page_modify` 不做 PageSchema 结构校验；
- 会话不支持重命名 / 删除。

---

## 15. 后端剩余项

### Agent

```text
MCP 标准 OAuth2
SSE 断线续传（Last-Event-ID）
Agent 操作审计（独立审计页）
管理员查看全部 Run / 会话
同步 /runs 的任务化（支持取消）
会话重命名 / 删除
free-ai 页面场景转内部接口
Agent 转发 free-ai 文本 delta（改善感知速度）
```

### 业务主线

```text
P2-4 Reranker
P2-6 生成质量 / golden set
P2-8 embedding 迁移
P2-9 收尾
P2-5 指标值（暂停）
```

---

## 16. 最小联调清单

- [ ] 登录拿 JWT
- [ ] SSE 能收到 `run.started`（含 `runId` / `conversationId`）
- [ ] 步骤时间线能追加
- [ ] 长 step 期间能收到 `ping`，不会误判断线
- [ ] `run.completed` 后直接拿到完整 Run（含 `result.agent`），无需再 GET
- [ ] `kind=page_draft` 时能读到 `artifacts.schema` 并应用到画布
- [ ] `kind=page_modify` 时能读到 `artifacts.diff`，且不显示"校验通过"
- [ ] 会话详情能拿到 `last_run_status` 与每条消息的 `run_id` / `kind` / `summary`
- [ ] 升级前的旧会话打开不报错
- [ ] 中断 SSE 后 `GET /runs/{id}` 立即返回 `cancelled`
- [ ] 失败时展示 `run.error` 原文
- [ ] `runs/list` 能按当前用户返回历史（result 已瘦身）
- [ ] 引用行能显示 `snippet` 正文
- [ ] 带 `pageId` 且页面无关联文档时，能看到回退 warning
- [ ] `cancel` 返回 409 时按"已结束"处理

---

## 17. 多轮会话

### 新建会话

```http
POST /api/agent/conversations
```

```json
{
  "title": "营收总览改版",
  "pageId": "2116091024491933698"
}
```

返回标准信封：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "id": "conversation-uuid",
    "title": "营收总览改版",
    "page_id": "2116091024491933698",
    "last_run_id": null,
    "created_at": "...",
    "updated_at": "..."
  }
}
```

### 发起会话 Run

```json
{
  "conversationId": "conversation-uuid",
  "goal": "在当前页面增加一个趋势图"
}
```

第二轮：

```json
{
  "conversationId": "conversation-uuid",
  "goal": "再大一点"
}
```

后端会按以下**优先级**决定生成基线（下面的顺序即实现顺序）：

```text
1. 会话有上一轮成功结果 → 用上一轮 PageSchema（保证连续修改不丢改动）
2. 否则用请求里的 pageSchema（首轮快照）
3. 都没有 → 按 pageId 读取已保存页面
```

⚠️ 第 1 条优先于第 3 条很重要：页面本身还没保存时，从 `pageId` 重新读取会拿到旧版本，
导致第一轮的改动被丢弃。

### 会话详情

```http
GET /api/agent/conversations/{id}
```

返回：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "conversation": {},
    "messages": [
      { "role": "user", "content": "...", "run_id": "uuid" },
      {
        "role": "assistant",
        "run_id": "uuid",
        "content": "已生成页面草稿：「营收总览」，4 个区块：筛选区、指标卡、趋势图、明细表，校验通过",
        "kind": "page_draft",
        "run_status": "succeeded",
        "summary": {
          "pageName": "营收总览",
          "blockCount": 4,
          "blockNames": ["筛选区", "指标卡", "趋势图", "明细表"],
          "elementCount": 26,
          "validated": true,
          "errorCount": 0,
          "warningCount": 0
        }
      }
    ],
    "last_run_status": "succeeded"
  }
}
```

字段说明：

| 字段 | 说明 |
|---|---|
| `messages[].run_id` | 该条消息所属的 Run，可回看当轮 `result.artifacts.schema` |
| `messages[].kind` | 与 `run.result.agent.kind` 一致，仅 assistant 消息有 |
| `messages[].summary` | 该轮结果摘要快照，**无需再 GET 即可渲染气泡卡片** |
| `messages[].run_status` | 该轮终态，历史里可直接区分成功/失败/中断 |
| `last_run_status` | 最近一轮 Run 的状态；`null` 表示还没有 Run |

`content` 本身就是可直接展示的一句话，已包含页名、区块名和校验结论，
所以即使前端不处理 `summary` 也能读懂历史。

`summary` 按 kind 不同而不同（与 `run.result.agent.summary` 同源）：

```text
page_draft / page_modify → pageName, blockCount, blockNames,
                           elementCount, validated, errorCount, warningCount,
                           diffCount（仅 modify）
plan                    → planId, confidence, sectionCount, citationCount ...
search                  → total, returned, fallback
```

⚠️ 该字段是**新增**：升级前产生的历史消息没有 `kind` / `summary` / `run_status`，
只有 `run_id` 和一句话。前端需要按"字段可能缺失"处理，缺失时回退到
`GET /runs/{run_id}` 或只展示 `content`。

`last_run_status` 只在**详情**里返回（列表不返回，避免逐条读 Run）。
前端可据此直接决定"轮询 / 只读展示"，不必先 `GET /runs/{id}` 探状态。

### 会话列表

```http
POST /api/agent/conversations/list
```

```json
{ "page": 1, "pageSize": 20 }
```

响应用标准信封，形状与 `runs/list` 一致：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "list": [
      {
        "id": "conversation-uuid",
        "title": "营收总览改版",
        "page_id": "2116091024491933698",
        "last_run_id": "uuid",
        "created_at": "2026-11-16T03:00:21.078242+00:00",
        "updated_at": "2026-11-16T03:10:02.123456+00:00"
      }
    ],
    "total": 1,
    "page": 1,
    "pageSize": 20
  }
}
```

字段约束：

```text
total      number（不是字符串）
updated_at 每轮 Run 结束都会更新，可直接用于左栏排序
list       不含 last_run_status，需要时调详情
```

---

## 18. run.result 契约

从当前版本开始，`run.result` 增加稳定字段，同时保留原有字段兼容：

```json
{
  "agent": {
    "kind": "page_draft",
    "summary": {
      "validated": true,
      "elementCount": 8
    },
    "artifacts": {
      "schema": {},
      "validation": {}
    }
  }
}
```

`kind` 取值：

```text
page
search
components
metrics
plan
page_draft
page_modify
noop
```

`page_draft` 与 `page_modify` 都表示"产生了可应用的 PageSchema"：

| kind | artifacts.schema | artifacts.diff | artifacts.validation |
|---|---|---|---|
| `page_draft` | 有 | 无 | **有**（free-ai `PageSchemaValidator` 结果） |
| `page_modify` | 有 | **有** | **无** |

⚠️ `page_modify` 目前**不做结构校验**：`artifacts.validation` 不存在。
前端不要因此显示"校验通过"，应提示"本次修改未做结构校验"。

使用建议：

```text
result.agent.summary   用于卡片/列表展示
result.agent.artifacts 用于预览、确认、保存
```

兼容字段：

```text
page_draft 仍保留 result.schema
page_modify 仍保留 result.schema / result.diff
plan 仍保留 result.plan / result.planId / result.summary 文本
search 仍保留 result.citations
```

### 各 kind 的 summary 字段

```text
page            → pageId, pageName, version, elementCount
search          → total, returned, fallback
components      → total
metrics         → total
plan            → planId, confidence, sectionCount, citationCount,
                  openQuestionCount, riskCount
page_draft      → pageName, blockCount, blockNames, elementCount,
                  validated, errorCount, warningCount
page_modify     → 同 page_draft，额外 diffCount
noop            → 空对象
```

### 列表差异

`POST /api/agent/runs/list` 只返回：

```text
result.agent.kind
result.agent.summary
```

不返回 `artifacts` 里的完整 Schema / Plan。升级前的老 Run 没有 `agent`，列表里 `result` 为 `null`。

完整内容请调用：

```http
GET /api/agent/runs/{id}
```

这样历史列表不会被大 Schema 拖慢。

---

## 19. 页面修改快速路径

页面修改不需要重新走 Plan。

请求：

```json
{
  "goal": "把标题改大一点",
  "pageId": "2103034169192497154",
  "pageSchema": {},
  "baseVersion": 14,
  "mode": "modify"
}
```

执行：

```text
modify_page
```

不会执行：

```text
plan_page
confirm_plan
generate_page
```

返回：

```text
run.result.agent.kind = page_modify
run.result.agent.artifacts.schema = 新 Schema
run.result.agent.artifacts.diff = 元素变更
```

diff 结构：

```json
{
  "added": [{ "id": "...", "type": "...", "name": "..." }],
  "removed": [],
  "modified": [{ "id": "...", "type": "...", "name": "..." }]
}
```

### 版本冲突

approve 前会校验：

```text
当前页面 version == run.baseVersion
```

不一致返回：

```text
页面已被修改，请刷新后重试
```

### 强制创建

如果传了 pageSchema 但仍然要整页重建：

```json
{ "mode": "create" }
```

则走：

```text
plan_page
→ confirm_plan
→ generate_page
```

---

## 20. 上游瞬时故障重试

只有**失败**才会重试，成功路径耗时不变。

适用范围：

```text
plan_page     重试 1 次
confirm_plan  重试 1 次
modify_page   重试 1 次
generate_page 不重试
```

判定条件：

```text
code=5000 一律可重试
code=1200 且 message 含
  连接失败 / 连接中断 / 响应超时 / 超时 /
  繁忙 / 暂不可用 / 稍后重试 / timeout
```

不可重试的例子：

```text
1002 未认证
1003 无权限
1200 参数或业务校验失败（不含上述关键词）
```

耗时影响：

```text
成功            → 不变
失败且可重试     → 多一次尝试（plan 约 +20s）
失败且不可重试   → 不变，直接失败
```

`generate_page` 故意不重试：单次约 70–90s，加倍会逼近网关 240s 上限。

---

## 21. 空结果与失败判定

页面动作（`generate_page` / `modify_page`）返回成功但产物不可用时，Run 会被判为 `failed`，
不会出现"成功但空白"的状态：

| 情况 | status | error |
|---|---|---|
| schema 缺失 | `failed` | `页面生成结果缺失，请调整描述后重试` |
| `elements` 为空 | `failed` | `页面生成结果为空，请调整描述后重试` |

此时 `approval_required` 强制为 `false`，前端不应出现"应用到画布"按钮。

这样处理后，`succeeded` + `kind=page_draft/page_modify` 一定带可用的 `artifacts.schema`。

---

## 22. 生成意图识别

后端按目标里的动词决定走"整页生成"还是"局部修改"：

```text
新建 / 创建 / 从零 / 重新生成 / 整页 / 生成 / 开发 / 实现 / 搭建 / 填充 / 补全
  → plan_page → confirm_plan → generate_page

改 / 修改 / 调整 / 增加 / 删除 / 替换 / 优化 / 再 / 大一点 / 小一点 / 标题 / 按钮 / 颜色 / 样式
  → modify_page（要求已有页面上下文）

同时命中两类 → 以 create 为准（不会误改已有页面）
```

`mode` 可强制覆盖：

```text
mode=create → 一定走整页生成
mode=modify → 一定走局部修改
```

所以像"新建一个营收总览页面"这种不含"生成"二字的表达也能正确进入生成链路。


---

## 23. 知识检索与引用

### 引用结构

`page/plan` 与 Agent 的 `plan_page` 返回的每条引用：

```json
{
  "chunkId": "2119673120003121154",
  "documentId": "2119673119680159745",
  "documentTitle": "营收总览-指标口径",
  "headingPath": "营收总览指标口径 > 1. 指标清单",
  "version": 1,
  "reason": "指标清单表格，给出 5 个指标的 code、名称、单位、粒度与计算方式",
  "snippet": "|code|名称|单位|粒度|计算方式| … |REV_TOTAL_FEE|持仓总电费|元|month|remote| …"
}
```

| 字段 | 说明 |
|---|---|
| `reason` | 模型给出的命中理由 |
| `snippet` | 命中正文，压平空白后截断到 241 字（含 `…`） |
| `documentId` | 文档 ID，可用于跳文档详情 |
| `headingPath` | 章节路径 |
| `version` | 文档版本 |

### pageId 过滤与回退

规划时若请求带 `pageId`，检索会先只查「关联到该页面」的文档：

```text
1. 按 pageId 过滤检索
2. 命中 0 条 → 去掉 pageId 重试一次（保留 moduleId 与自定义过滤）
3. 仍然 0 条 → 不给引用
```

对应 `warnings` 文案：

| 文案 | 含义 |
|---|---|
| `该页面未关联知识文档，已改用全库检索补充引用` | 回退成功，引用来自全库 |
| `未检索到相关知识文档，本次规划仅依据资源清单，字段名需人工核对` | 无任何文档依据，字段名是推测的 |
| `知识检索不可用（…），本次规划不含文档引用` | 检索服务异常 |

⚠️ 第三种与第二种不同：前者是服务故障，后者是库中确实没有。

**前端必须展示 `warnings`**，尤其是第二种——它表示规划里的指标字段名、接口路径
没有文档支撑，用户确认规划前应当知情。
