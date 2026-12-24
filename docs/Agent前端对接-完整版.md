# Agent 服务 · 前端完整对接文档

> 本文档合并了此前的「前端改动清单」「接口对接」「后端处置说明」三份内容，是**唯一需要阅读的版本**。
> 所有结论均在网关 `http://192.168.9.147:8080` 上实测。
>
> | 项 | 值 |
> |---|---|
> | 文档版本 | 2026-11-17（2026-12-24 增补 `step.progress`） |
> | 服务 | `free-agent`（Python），经 `free-gateway:8080` 暴露 |
> | 前端入口 | `/api/agent/**` |

---

## 目录

1. [必改清单（先看这个）](#1-必改清单先看这个)
2. [接入前须知](#2-接入前须知)
3. [接口总览](#3-接口总览)
4. [请求契约](#4-请求契约)
5. [SSE 实时执行](#5-sse-实时执行)
6. [查询 Run](#6-查询-run)
7. [Run 历史](#7-run-历史)
8. [会话与多轮](#8-会话与多轮)（含 [8.7 会话整理](#87-会话整理重命名--归档--删除--分组)）
9. [run.result 契约](#9-runresult-契约)
10. [页面修改快路径](#10-页面修改快路径)
11. [知识检索与引用](#11-知识检索与引用)
12. [空结果与失败判定](#12-空结果与失败判定)
13. [意图识别与 mode](#13-意图识别与-mode)
14. [保存与发布（当前不使用）](#14-保存与发布当前不使用)
15. [错误码](#15-错误码)
16. [推荐交互与判断代码](#16-推荐交互与判断代码)
17. [不需要改的](#17-不需要改的)
18. [联调自测清单](#18-联调自测清单)
19. [已知限制与后续](#19-已知限制与后续)
20. [附录：实测数据](#20-附录实测数据)

---

## 1. 必改清单（先看这个）

只有 **4 处必须改**，其余是按需优化。

### 1.1 必须处理 `ping` 事件

后端每 **15 秒**发一帧心跳，防止长 step 被前端或中间代理误判断线。

```text
event: ping
data: {"code": 0, "message": "ok", "data": {}}
```

**为什么必须改**：如果解析器需要显式匹配事件名才能继续读流，不处理 `ping`
会导致长任务卡住。

```ts
// 收到任何帧都重置空闲计时器；ping 不渲染
switch (event) {
  case 'run.started': /* ... */ break;
  case 'step.completed': /* ... */ break;
  case 'ping': armIdle(); break;        // ← 新增，然后 continue
  case 'run.completed': /* ... */ break;
  case 'run.failed': /* ... */ break;
}
```

实测心跳节奏：`PING_TIMES=[15.1, 30.1]`，`PING_GAPS=[15.0]`。

### 1.2 `run.completed` 直接下发完整 AgentRun

旧文档写的是"只回 `{id, status}`"，实际一直是**完整 Run**。现在文档已改正，
前端可以省掉一次 `GET /runs/{id}`。

```ts
// 之前：completed 后再请求一次详情
// 现在：直接用事件里的 data
yield { type: 'completed', data: toAgentRun(payload.data) };
```

`GET /runs/{id}` 保留用途：流中断对账、历史消息点开某一轮。

### 1.3 会话历史消息新增 3 个字段

这是「历史只显示『已生成页面草稿，校验=True』」的修复。

```json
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
    "topLevelElementCount": 1,
    "validated": true,
    "errorCount": 0,
    "warningCount": 0
  }
}
```

⚠️ `topLevelElementCount` 是**顶层 elements 数量**。生成的页面顶层只有一个 `PageContainer`，
所以它通常是 **1**。真实结构用 `blockCount` / `blockNames` 表达。

> 该字段原名 `elementCount`，因为太容易被误当"元素总数"而在 2026-11-17 改名为
> `topLevelElementCount`。**历史数据已全量迁移**，不需要做兼容回退。

```ts
// 优先用 summary 渲染结构化卡片
if (msg.summary?.pageName) {
  renderCard({
    title: msg.summary.pageName,
    blocks: msg.summary.blockNames,
    validated: msg.summary.validated,
    warnings: msg.summary.warningCount,
  });
} else {
  renderText(msg.content);   // 旧消息或非页面类结果
}
```

⚠️ **升级前的旧消息没有这三个字段**，必须按"字段可能缺失"处理。

### 1.4 `page_modify` 的语义

`kind` 现在是 **9 个**：`page / search / components / metrics / materials / plan /
page_draft / page_modify / noop`。

| kind | artifacts.schema | artifacts.diff | artifacts.validation |
|---|---|---|---|
| `page_draft`（整页生成） | 有 | 无 | 有 |
| `page_modify`（局部修改） | 有 | **有** | 有 |

```ts
const canApply = ['page_draft', 'page_modify'].includes(kind);

// 两种 kind 都有校验结果，可以同样展示
renderValidation(artifacts.validation);

// modify 额外有 diff
if (kind === 'page_modify' && artifacts.diff) {
  renderDiff(artifacts.diff);
}
```

⚠️ 2026-11-17 修正：此前 `page_modify` 的 `artifacts.validation` 缺失，
`summary` 里的 `validated/errorCount/warningCount` 因此没有依据。
现在两种 kind 都下发完整 `validation`，计数器与报告一致。

`validation` 结构：

```json
{
  "validated": true,
  "errors": [{ "code": "UNKNOWN_PROP", "severity": "error", "target": "...", "message": "..." }],
  "warnings": [{ "code": "CONTRACT_STYLE_DEFAULTED", "severity": "info", "target": "style", "message": "..." }],
  "catalogCoverage": 0.92
}
```

校验未执行时（如校验功能被关闭），**这三个计数器与 `validation` 都不会出现**，
不要按 0 处理。

### 优先级

```text
P0  ping 事件处理            → 不处理会导致长任务流卡住
P0  run.completed 直接用      → 避免多余往返 + "详情加载失败"
P0  历史消息渲染 summary      → 本次核心体验修复
P0  字段改名 topLevelElementCount → 避免误当元素总数
P1  last_run_status 轮询判断  → §8.4
P1  中断/失败文案读 run.error → §5.6
P2  步骤 detail 重试标记      → §5.7
```

---

## 2. 接入前须知

### 2.1 调用链路

```text
浏览器 → free-gateway:8080
       → /api/agent/** → free-agent:8085
       → free-agent 带用户 JWT 调 Java（权限/ACL/数据都在 Java）
```

前端**不直连** `free-agent:8085`。

### 2.2 请求头

```http
Authorization: Bearer <accessToken>
Content-Type: application/json
```

⚠️ **不要自己发 `X-User-Id`**。身份由网关校验 JWT 后注入，客户端发的同名头会被网关剥离。
Agent 只信任网关注入的值——这样与 Java 服务的信任模型保持一致。

直接访问 8085 且不带 `X-User-Id` 会返回 `401`。

### 2.3 响应信封

所有 `/api/agent/**` 的 JSON 响应统一为：

```json
{ "code": 0, "message": "ok", "data": {} }
```

SSE 的每个 `data` 也是同一信封。业务成败优先看 `code`，不要只看 HTTP 状态码。

### 2.4 耗时预期

Agent 是异步长任务，**优先用 SSE**；普通 `POST /runs` 可能因前端/网关超时被中断。

| 步骤 | 典型耗时 |
|---|---|
| `plan_page` | 15–25 秒 |
| `confirm_plan` | < 1 秒 |
| `generate_page` | 60–120 秒 |
| `modify_page` | 20–60 秒 |

上游瞬时故障时后端自动重试 **1 次**（仅 `plan_page` / `confirm_plan` / `modify_page`），
单个 step 最坏可能翻倍。SSE 空闲超时请设 **≥ 240 秒**，并用 `ping` 续期。

### 2.5 能力边界

```text
Python 只做编排与状态；权限、ACL、数据、写页面都在 Java。
不调 approve 时，Run 只产草稿，不产生任何页面写入。
```

### 2.6 本文档相对上一版的变更

| 变更 | 影响 | 章节 |
|---|---|---|
| SSE 新增 `ping`（15s） | **必须处理** | §1.1 / §5.3 |
| `run.completed` 直接给完整 Run | 可省一次 GET | §1.2 |
| 会话消息新增 `kind`/`summary`/`run_status` | 历史可直接渲染 | §1.3 / §8.3 |
| 会话详情新增 `last_run_status` | 可预判是否轮询 | §8.4 |
| `kind` 新增 `page_modify` | 修改也要能"应用到画布" | §1.4 / §9.3 |
| `page_modify` 现在也带 `artifacts.validation` | 两种 kind 都可展示校验 | §1.4 / §9.2 |
| `summary.elementCount` → `topLevelElementCount` | **字段改名**，历史数据已迁移 | §1.3 / §9.4 |
| 无校验时不下发 `validated/errorCount/warningCount` | 不要按 0 处理 | §1.4 / §9.4 |
| 引用新增 `snippet`/`headingPath`/`documentId` | 引用行不再空白 | §11.2 |
| `pageId` 无命中时回退全库检索 | `warnings` 有新文案，必须展示 | §11.3 |
| 生成结果为空判 `failed` | 不再"成功但空白" | §12 |
| 断开/取消/崩溃有明确终态 | 不再永远 `running` | §5.6 |
| 上游瞬时故障自动重试 1 次 | step 可翻倍，`detail` 有标记 | §5.7 |
| 身份改为信任网关注入头 | **前端不用改** | §2.2 |
| **`mode` 变成严格枚举** | **传其它值/空串直接 422** | §4 |
| **网关超时 240s → 600s** | 前端总超时也要跟着放宽 | §5.5 |
| 单用户并发上限 3（429） | 需处理 429 + code 1200 | §15 |

---

## 3. 接口总览

| 方法 | 路径 | 用途 | 现状 |
|---|---|---|---|
| POST | `/api/agent/conversations` | 新建会话 | 使用 |
| POST | `/api/agent/conversations/list` | 会话列表（支持 `groupId` / `includeArchived`） | 使用 |
| GET | `/api/agent/conversations/{id}` | 会话详情与消息 | 使用 |
| POST | `/api/agent/conversations/rename` | 重命名会话 | **新增** |
| POST | `/api/agent/conversations/archive` | 归档 / 取消归档 | **新增** |
| POST | `/api/agent/conversations/move` | 移到分组 / 移回未分组 | **新增** |
| POST | `/api/agent/conversations/delete` | 软删会话（幂等） | **新增** |
| POST | `/api/agent/conversation-groups/create` | 新建分组 | **新增** |
| POST | `/api/agent/conversation-groups/list` | 分组列表（按 sort_order） | **新增** |
| POST | `/api/agent/conversation-groups/update` | 分组改名 | **新增** |
| POST | `/api/agent/conversation-groups/reorder` | 分组排序 | **新增** |
| POST | `/api/agent/conversation-groups/delete` | 删分组（会话回未分组） | **新增** |
| POST | `/api/agent/stream` | SSE 实时执行 | **主入口** |
| GET | `/api/agent/runs/{id}` | 查询 Run（对账/回看） | 使用 |
| POST | `/api/agent/runs` | 同步执行 | 备用（有超时风险） |
| POST | `/api/agent/runs/list` | Run 历史 | 可选（已改用会话） |
| POST | `/api/agent/runs/{id}/approve` | 确认并保存页面 | 当前不用 |
| POST | `/api/agent/runs/{id}/publish` | 发布页面 | 当前不用 |
| POST | `/api/agent/runs/{id}/cancel` | 取消 SSE | 使用 |

---

## 4. 请求契约

`/api/agent/runs` 与 `/api/agent/stream` **完全同构**（同一个 `AgentRunRequest`）。
多轮和快路径都走 `/stream`，**不需要改走 `/runs`**。

```json
{
  "goal": "规划并生成一个营收总览页面",
  "pageId": "2103034169192497154",
  "moduleId": "2112373170365976578",
  "pageSchema": { "elements": [], "elementsMap": {} },
  "baseVersion": "1.0.14",
  "mode": "auto",
  "conversationId": "conversation-uuid"
}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `goal` | **是** | 1–4000 字符 |
| `pageId` | 否 | 当前页面；有则先读页面，并把 Schema 作为生成上下文 |
| `moduleId` | 否 | 当前模块（2026-12-18 新增）。规划/生成/修改/修复与 `list_materials` 都按它过滤物料、参考页、指标；**建议每轮都传**（后端不按会话持久化）。规划过的页面在生成时会沿用规划草稿里的 moduleId |
| `pageSchema` | 否 | 编辑器**未保存**的 Schema；首轮传一次即可 |
| `baseVersion` | 否 | 仅 `approve` 校验用，`/runs` 与 `/stream` 不校验；页面版本号为语义化字符串 `1.0.x`，同时兼容旧整数（`14` 与 `"1.0.14"` 等价） |
| `mode` | 否 | **只能是** `auto`（默认）/ `create` / `modify`，见 §13 |
| `conversationId` | 否 | 有则启用多轮上下文，见 §8 |

⚠️ **`mode` 是严格枚举**（2026-11-17 起）：传其它值、或传空字符串 `""`，接口直接返回
**HTTP 422 + `code=1001`**，不会按 `auto` 处理。

```text
正确：不传（=auto）/ "auto" / "create" / "modify"
错误："diagnose" / "" / null 之外的任何其它字符串
```

所以拼装请求时不要写成 `mode: mode ?? ''`——**要么给三个合法值之一，要么整个字段不传**。

典型用法：

```ts
// 首轮（从编辑器发起）
{
  goal: '规划并生成一个营收总览页面',
  pageId,
  pageSchema: currentSchema,   // 有未保存修改时传
  mode: 'create',
  conversationId,
}

// 后续轮（继续调整）
{
  goal: '把标题改大一点',
  conversationId,
  mode: 'modify',              // pageSchema 由后端从上一轮继承
}

// 只查询知识（不需要页面）
{
  goal: '营收总览的指标口径是什么',
  mode: 'auto',
}
```

`baseVersion` 说明：

```text
不传 → 跳过冲突校验，不会报错（当前前端正是如此，安全）
传了 → approve 时比对「当前页面 version == run.base_version」
        （两边都按语义化版本归一：整数 14 / "14" 视为 1.0.14；字符串按字面比较，如 1.0.9 != 1.0.10）
```

---

## 5. SSE 实时执行

```http
POST /api/agent/stream
```

必须用 `fetch` + `ReadableStream`，**不能用 EventSource**（POST + 自定义头）。

### 5.1 完整示例

```ts
const response = await fetch('/api/agent/stream', {
  method: 'POST',
  headers: {
    Authorization: `Bearer ${token}`,
    'Content-Type': 'application/json',
  },
  body: JSON.stringify({ goal, pageId, conversationId, mode: 'auto' }),
});

// 流建立前的错误是普通 JSON 信封，需按 Content-Type 分流
if (!response.headers.get('content-type')?.includes('text/event-stream')) {
  const envelope = await response.json();
  throw new Error(envelope.message);
}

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

    const envelope = JSON.parse(dataLine);
    const data = envelope.data;

    // run.failed 本身就是 code != 0，不要当异常抛
    if (envelope.code !== 0 && event !== 'run.failed') {
      throw new Error(envelope.message);
    }

    switch (event) {
      case 'run.started':
        armIdle();
        runId = data.runId;            // 用于后续 cancel / 对账
        conversationId ||= data.conversationId;
        break;
      case 'step.completed':
        armIdle();
        appendStep(data);              // { index, tool, status, detail, latency_ms }
        break;
      case 'step.progress':
        armIdle();
        onProgress?.(data);            // 可选：不改也能正常收其它事件
        break;
      case 'ping':
        armIdle();                     // ← 必须，否则长任务被判断线
        break;
      case 'run.completed':
        finish(toAgentRun(data));      // data 就是完整 AgentRun
        break;
      case 'run.failed':
        finish(toAgentRun(data));      // 同时展示 envelope.message
        break;
    }
  }
}
```

### 5.2 事件列表

```text
run.started
step.progress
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

`step.completed`：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "index": 1,
    "tool": "plan_page",
    "status": "succeeded",
    "detail": null,
    "latency_ms": 18800
  }
}
```

`step.progress`（2026-12-24 新增，**向后兼容**；不监听也能正常收到其它事件）：

```json
{ "code": 0, "message": "ok", "data": { "type": "step.started", "tool": "plan_page", "index": 1 } }
```

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "type": "tool.progress",
    "tool": "generate_page",
    "phase": "content",
    "reasoningChars": 1191,
    "contentChars": 955,
    "elapsedMs": 14389,
    "preview": "……"
  }
}
```

- `type=step.started`：某个工具**开始前**发。`plan_page`（约 20s）与 `generate_page`（约 80s）
  开始前先发这条，前端可以把该步显示为「进行中」，不再是长时间黑盒等待。
- `type=tool.progress`：`generate_page` / `modify_page` / `repair_page` 执行期间约 **0.5s 一条**。
  `phase` 为 `reasoning`（模型思考）或 `content`（正在写的 PageSchema）；`reasoningChars` /
  `contentChars` 是该步累计字符数；`elapsedMs` 是该步已耗时；`preview` 是当前阶段最后
  ≤160 字符，可直接做滚动预览，也可以只用来显示进度。
- 进度事件**不落库**，不改 `steps` / `run.completed`；纯展示用，可忽略。

`ping`：

```json
{ "code": 0, "message": "ok", "data": {} }
```

`run.completed`：完整 AgentRun（含 `steps` 与 `result.artifacts`）。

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

`data.runId` 与 `data.id` 都等于当前 Run ID；优先用 `runId`，取不到回退到
`run.started` 的 runId。

### 5.3 心跳

每 15 秒一帧 `event: ping`，即使某个 step 长时间无输出也会持续发送。

> 2026-12-24 起，慢步骤（规划/生成）期间还会持续收到 `step.progress`（见 5.2）；
> `ping` 仍然保留，两者的作用不同：`ping` 只保活/续期，`progress` 是可见进度。

```text
用途：续期前端空闲超时 + 保活中间代理
处理：只重置计时器，不渲染、不追加步骤
```

### 5.4 增量步骤

后端每次推送的是**全量 Run 快照**，但只对**新增**的 step 发 `step.completed`。
前端按 `step.index` 去重即可。

### 5.5 超时设置（空闲 vs 总时长，别混）

**两种超时要分开算**：

```ts
// ① 空闲超时：收到任意帧（含 ping）就重置 —— 240 秒够用，ping 每 15 秒续一次
const IDLE_TIMEOUT_MS = 240_000;

// ② 总时长上限：一次 run 实测可能到 260 秒+，不要设 240 秒否则会误杀
const TOTAL_TIMEOUT_MS = 420_000;
```

实测耗时（10 条用例，经网关，含三步链路）：

```text
页面生成   c1 206s / c2 261s / c3 205s / c4 227s / c5 257s
局部修改   m1 89s / m2 100s / m3 57s
查询问答   q1 23s / q2 14s
```

⚠️ **网关侧已把 `/api/agent/**` 的响应超时从 240 秒放宽到 600 秒**
（`agent.response-timeout-ms`，默认 600000）。如果前端或前置 Nginx 还写着 240 秒总超时，
长任务会在客户端被掐断，表现为"没反应/连接中断"，但服务端其实是成功的。

所以：

```text
P0  ping 必须重置空闲计时器（§1.1）
P0  总超时 ≥ 420 秒，或干脆不设总超时、只靠空闲超时兜底
P1  取消按钮要可用（§11），让用户能主动放弃
```

### 5.6 断开、取消与终态

| 触发方式 | status | error |
|---|---|---|
| 前端断开 SSE（关弹框/切页/abort） | `cancelled` | `客户端断开连接` |
| 调 `POST /runs/{id}/cancel` | `cancelled` | `运行已取消` |
| 服务进程崩溃 | `failed`（读取时对账，10 分钟后） | `运行中断：服务重启或连接中断，请重新发起` |
| 业务/上游失败 | `failed` | 具体原因，**保证非空** |

```ts
// 断流后一次 GET 对账即可，不会一直 running
const run = await getAgentRunApi(runId);
if (run.status !== 'running') stopPolling();

// 失败文案直接读 run.error，不要用通用兜底
message = run.error ?? '执行失败';
```

### 5.7 步骤 `detail` 的重试标记

```text
null              → 一次成功
"重试 1 次后成功"  → 上游瞬时故障，后端已自动重试
"尝试 2 次"        → 重试后仍失败
```

前端**不要再自己重试 plan**，否则变成双倍耗时。

### 5.8 步骤类型

| tool | 中文 | 说明 |
|---|---|---|
| `get_page` | 查询页面 | 带 `pageId` 时第一步 |
| `search_knowledge` | 知识检索 | 目标含"先检索/先查"时 |
| `list_components` | 组件目录 | 问"有哪些组件" |
| `list_metrics` | 指标定义 | 问"指标口径/有哪些指标" |
| `list_materials` | 查询物料 | 找素材/问"有哪些图片、图标"（只读，2026-12-18 新增） |
| `plan_page` | 生成规划 | 复杂任务先规划 |
| `confirm_plan` | 确认规划 | 内部一步，< 1 秒 |
| `generate_page` | 生成页面 | 整页生成，60–120 秒 |
| `modify_page` | 修改页面 | 局部修改，20–60 秒 |

前端按 `tool` 展示中文名；未知 `tool` 原样显示即可（后端可能新增）。

---

## 6. 查询 Run

```http
GET /api/agent/runs/{id}
```

用于：SSE 断开后对账、轮询进度、打开历史某一轮的完整结果。

返回**完整** AgentRun（与 `run.completed` 同构）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "id": "uuid",
    "user_id": "1",
    "conversation_id": "uuid",
    "goal": "...",
    "page_id": null,
    "base_version": null,
    "status": "succeeded",
    "steps": [],
    "result": { "agent": { "kind": "page_draft", "summary": {}, "artifacts": { "schema": {} } } },
    "answer": "...",
    "approval_required": true,
    "saved_page_id": null,
    "published": false,
    "created_at": "2026-11-16T03:00:21.078242+00:00",
    "error": null
  }
}
```

说明：

- 只能查当前用户自己的 Run，越权返回 **404**（不泄露是否存在）；
- 读取时会顺带对账：`running` 但进程无该任务且超 10 分钟 → 改成 `failed`；
- Run 持久化在 Redis，TTL **30 天**。

---

## 7. Run 历史

```http
POST /api/agent/runs/list
```

```json
{ "page": 1, "pageSize": 20, "status": "succeeded" }
```

`status` 可选：`running / succeeded / failed / cancelled`。

返回：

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
    "total": 54,
    "page": 1,
    "pageSize": 20
  }
}
```

⚠️ 列表是**瘦身版** `result`：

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
读取时会对账卡死的 running
```

> 当前前端已改用「会话」作为历史单位，这个接口可以不用；但**不要假设** list 里有完整 result。

---

## 8. 会话与多轮

### 8.1 新建会话

```http
POST /api/agent/conversations
```

```json
{
  "title": "营收总览改版",
  "pageId": "2116091024491933698"
}
```

返回：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "id": "conversation-uuid",
    "user_id": "1",
    "title": "营收总览改版",
    "page_id": "2116091024491933698",
    "last_run_id": null,
    "created_at": "2026-11-17T03:10:55.680574+00:00",
    "updated_at": "2026-11-17T03:10:55.680574+00:00"
  }
}
```

### 8.2 会话列表

```http
POST /api/agent/conversations/list
```

```json
{ "page": 1, "pageSize": 20 }
```

返回：

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "list": [
      {
        "id": "uuid",
        "user_id": "1",
        "title": "营收总览改版",
        "page_id": "2116091024491933698",
        "last_run_id": "uuid",
        "created_at": "2026-11-17T03:10:55.680574+00:00",
        "updated_at": "2026-11-17T03:10:55.680574+00:00"
      }
    ],
    "total": 24,
    "page": 1,
    "pageSize": 2
  }
}
```

确认三点：

```text
total      number（不是字符串）
updated_at 每轮 Run 结束都会更新，可直接用于左栏排序
list       不含 last_run_status
```

### 8.3 会话详情

```http
GET /api/agent/conversations/{id}
```

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "conversation": {},
    "messages": [
      {
        "role": "user",
        "content": "按这张截图生成页面",
        "run_id": "uuid",
        "image_ids": ["6aff9f1a77f96942514a31c0"],
        "images": [
          {
            "imageId": "6aff9f1a77f96942514a31c0",
            "filename": "出清方案管理.png",
            "contentType": "image/png",
            "size": 546229,
            "width": 3840,
            "height": 2160,
            "expiresAt": "2026-11-27 09:15:06"
          }
        ]
      },
      {
        "role": "assistant",
        "run_id": "uuid",
        "content": "已生成页面草稿：「营收总览」，4 个区块：…，校验通过",
        "kind": "page_draft",
        "run_status": "succeeded",
        "summary": {
          "pageName": "营收总览",
          "blockCount": 4,
          "blockNames": ["筛选区", "指标卡", "趋势图", "明细表"],
          "topLevelElementCount": 1,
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

| 字段 | 说明 |
|---|---|
| `messages[].run_id` | 该条消息所属 Run，可回看当轮 `artifacts.schema` |
| `messages[].kind` | 同 `run.result.agent.kind`，仅 assistant 有 |
| `messages[].summary` | 该轮结果摘要快照，**无需再 GET 即可渲染气泡** |
| `messages[].run_status` | 该轮终态，可区分成功/失败/中断 |
| `messages[].image_ids` | 该轮带过的参考图 id（内部去重依据，展示请用 `images`） |
| `messages[].images` | 参考图元数据快照，用于刷新后恢复缩略图（见下） |
| `last_run_status` | 最近一轮状态；`null` 表示还没有 Run |

#### `messages[].images`（参考图快照）

**2026-11-20 新增**。图片本身 7 天 TTL 后从服务端消失，所以元数据在**写入时**被抓成快照：

```json
{
  "imageId": "6aff9f1a77f96942514a31c0",
  "filename": "出清方案管理.png",
  "contentType": "image/png",
  "size": 546229,
  "width": 3840,
  "height": 2160,
  "expiresAt": "2026-11-27 09:15:06"
}
```

| 字段 | 说明 |
|---|---|
| `imageId` | 调 `GET /api/ai/images/raw?id=` 取图 |
| `filename` | 预览标题；过期时用于「已过期：xxx.png」文案 |
| `contentType` | `image/png` / `image/jpeg` |
| `size` | 字节数 |
| `width` / `height` | 像素尺寸 |
| `expiresAt` | 过期时间；过了这个点 `raw` 会返回 1100 |

⚠️ 这几个字段是**驼峰**（与 free-ai 的 `AiImageVO` 完全一致，前端可复用同一个 TS 类型），
而消息自身的字段仍是 snake_case（`conversation_id` / `run_status` …）。

⚠️ 拿不到元数据时（图片已过期 / 已删除 / free-ai 暂时不可用），对象只剩 `imageId`，
其余字段为 `null`——**不要因为 `filename` 为空就不渲染**，用 id 也能取图或显示占位。

不带图的轮次 `images` 是 `[]`（空数组），不是 `null`。

#### `run.image_ids`

`GET /api/agent/runs/{id}` 与 `run.completed` 的 Run 对象新增 `image_ids`，
点「查看这一轮结果」时可直接显示当轮配图。

#### 多轮时图片会不会自动延续

**不会。** 当前语义（2026-11-20 确认）：

```text
第 1 轮：带 imageIds → 模型看到图
第 2 轮：不带 imageIds → 不发图；历史里有 [附带参考图] 文本标记，
                        模型知道「当时有图」，但看不到图内容
第 2 轮：再带同一个 imageId → 后端**跳过**（已成功用过，省 token）
                        除非请求带 resendImages: true
```

所以要跨轮继续用图，前端要么每轮重新带上 `imageIds`，要么引导用户重新附加。
`resendImages: true` 是「强制重发」的逃生口（例如「完全按截图重新生成」）。

`content` 本身已是可读的一句话（含页名、区块名、校验结论），
即使不处理 `summary` 也能读懂历史。

`summary` 按 kind 不同而不同，见 §9.4。

⚠️ 升级前的旧消息没有 `kind` / `summary` / `run_status`，只有 `run_id` + 一句话。

### 8.4 用 `last_run_status` 决定轮询

```ts
const detail = await getConversationApi(id);
if (detail.last_run_status === 'running') {
  startPolling(detail.conversation.last_run_id);
} else {
  renderReadonly(detail);   // 省掉一次 Run 探测
}
```

`last_run_status` **只在详情返回**，列表不返回（避免列表逐条读 Run）。

### 8.5 多轮基线优先级

后端按以下顺序决定生成基线：

```text
1. 会话有上一轮成功结果 → 用上一轮 PageSchema
2. 否则用请求里的 pageSchema（首轮快照）
3. 都没有 → 按 pageId 读取已保存页面
```

⚠️ 第 1 条优先于第 3 条很重要：页面还没保存时，从 `pageId` 重新读取会拿到旧版本，
导致第一轮的改动被丢弃。

所以前端**只需要在首轮传 `pageSchema`**，后续轮由后端继承。

### 8.6 会话归属

会话同样按用户隔离，越权返回 404。

### 8.7 会话整理（重命名 / 归档 / 删除 / 分组）

**2026-11-20 新增**。此前这四个能力都没有（`rename`/`delete` 探到 405）。

#### 会话对象新增 4 个字段

```json
{
  "id": "uuid",
  "user_id": "1",
  "title": "营收改版",
  "page_id": "2116091024491933698",
  "last_run_id": "uuid",
  "created_at": "...",
  "updated_at": "...",
  "archived": false,
  "deleted": false,
  "deleted_at": null,
  "group_id": null
}
```

| 字段 | 说明 |
|---|---|
| `archived` | 归档标记。**归档后默认列表不返回**，需要显式带上 `includeArchived` |
| `deleted` | 软删标记。软删后列表与详情都取不到，但数据保留 |
| `deleted_at` | 删除时间；未删除为 `null` |
| `group_id` | 所属分组；`null` = 未分组 |

存量会话反序列化时自动补默认值（`archived=false`、`deleted=false`、`group_id=null`），
**不需要前端做兼容判断**。

#### 会话操作（4 个端点）

```http
POST /api/agent/conversations/rename   { "id": "...", "title": "营收改版" }
POST /api/agent/conversations/archive  { "id": "...", "archived": true }
POST /api/agent/conversations/move     { "id": "...", "groupId": "g-1" }   // null = 移回未分组
POST /api/agent/conversations/delete   { "id": "..." }
```

- `rename` / `archive` / `move` 的 `data` 是**更新后的完整会话对象**，可直接替换本地缓存。
- `delete` 的 `data` 是 `{ "id": "...", "deleted": true }`。
- **`delete` 幂等**：重复调用返回同样结果，不会第二次变成 404。

⚠️ **`rename` 不会刷新 `updated_at`**，这是刻意的：列表按 `updated_at` 倒序，
改名不该把会话顶到最前面。所以**改名后不要按 `updated_at` 重排列表**，只替换标题。

#### 分组（独立实体，5 个端点）

分组是**用户私有、一级、无嵌套**的实体，与会话分开存：

```http
POST /api/agent/conversation-groups/create   { "name": "产品需求" }
POST /api/agent/conversation-groups/list     { }
POST /api/agent/conversation-groups/update   { "id": "g-1", "name": "产品需求（旧）" }
POST /api/agent/conversation-groups/reorder  { "ids": ["g-2", "g-1", "g-3"] }
POST /api/agent/conversation-groups/delete   { "id": "g-1" }
```

分组对象：

```json
{ "id": "g-1", "user_id": "1", "name": "产品需求", "sort_order": 0,
  "created_at": "...", "updated_at": "..." }
```

`list` 返回 `{ "list": [...], "total": n }`，**已按 `sort_order` 升序**。

⚠️ 路由前缀是 `/conversation-groups` 而不是 `/conversations/groups` ——
后者会和 `GET /conversations/{id}` 的路径变量冲突。

`delete` 的返回：

```json
{ "id": "g-1", "deleted": true, "movedConversationIds": ["c-1", "c-2"] }
```

⚠️ **删分组不会删会话**：其下会话的 `group_id` 被置空、回到"未分组"。
`movedConversationIds` 就是被移动的会话，前端可直接把本地缓存的 `group_id` 清空。

#### 列表新增两个过滤参数

```json
{
  "page": 1,
  "pageSize": 20,
  "groupId": "g-1",          // 可选：只看某个分组
  "includeArchived": false   // 可选：默认 false，归档会话不返回
}
```

```text
先过滤再分页：total 是过滤后的数量，可直接用于分页器
不传 groupId：返回全部（含未分组）
```

#### 渲染建议

后端只返回**扁平的会话列表 + 每个会话的 `group_id`**，不返回嵌套结构。
左侧分组树由前端拼装：

```ts
const groups = await listConversationGroups();       // 已按 sort_order 排好
const { list } = await listConversations({ pageSize: 100, includeArchived: false });

const byGroup = new Map<string | null, Conversation[]>();
for (const conv of list) {
  const key = conv.group_id ?? null;
  byGroup.set(key, [...(byGroup.get(key) ?? []), conv]);
}

// 渲染：未分组置顶或置底（产品定），然后按 groups 顺序
```

#### 错误码

| 场景 | 返回 |
|---|---|
| 会话/分组不存在、或不属于当前用户 | `404` + `code=1100` |
| 标题/名称空或超长、分组同名、分组数超 50 | `400` + `code=1001` |
| 缺 `Authorization` | `401` + `code=1002` |

⚠️ **不存在与越权返回完全一样的响应**，前端无法据 code 判断"这个 id 是别人的"。

---

## 9. run.result 契约

`result` 有稳定契约，不再是"不透明 JSON"：

```json
{
  "agent": {
    "kind": "page_draft",
    "summary": { "pageName": "营收总览", "validated": true },
    "artifacts": { "schema": {}, "validation": {} }
  }
}
```

分层理由：

```text
summary   小而稳定 → 列表、气泡、卡片
artifacts 大而变化 → 预览、应用、保存
```

### 9.1 kind 取值

```text
page           只读了页面
search         知识检索
components     组件目录
metrics        指标列表
materials      物料列表（只读；2026-12-18 新增）
plan           只做了规划
page_draft     整页生成
page_modify    局部修改
noop           没产生结果
```

### 9.2 page_draft / page_modify 差异

| kind | artifacts.schema | artifacts.diff | artifacts.validation |
|---|---|---|---|
| `page_draft` | 有 | 无 | 有（结构与引用校验） |
| `page_modify` | 有 | **有** | 有（同一套校验器） |

`diff` 结构：

```json
{
  "added": [{ "id": "el_x", "type": "CardPro", "name": "新增卡片" }],
  "removed": [],
  "modified": [{ "id": "el_title", "type": "Title", "name": "标题" }]
}
```

### 9.3 判断是否可应用到画布

```ts
const agent = run.result?.agent;
const kind = agent?.kind;
const artifacts = agent?.artifacts ?? {};

const canApply =
  run.status === 'succeeded' &&
  (kind === 'page_draft' || kind === 'page_modify') &&
  !!artifacts.schema?.elements?.length;

// 两种 kind 都有校验结果（校验关闭时不出现，注意判空）
const showValidation = !!artifacts.validation;

// modify 额外有 diff
const showDiff = kind === 'page_modify' && !!artifacts.diff;
```

### 9.4 各 kind 的 summary 字段

```text
page           → pageId, pageName, version, topLevelElementCount
search         → total, returned, fallback
components     → total
metrics        → total
materials      → total, items（items 为最多 20 条 {name, type, url, tags}）
plan           → planId, confidence, sectionCount, citationCount,
                 openQuestionCount, riskCount
page_draft     → pageName, blockCount, blockNames, topLevelElementCount,
                 validated, errorCount, warningCount
page_modify    → 同 page_draft，额外 diffCount
noop           → 空对象
```

⚠️ 两条约束：

```text
1. validated / errorCount / warningCount 只在「校验确实执行了」时出现；
   校验关闭时这三个键整体缺失，不要按 0 或 false 处理。

2. topLevelElementCount 是顶层 elements 数量（通常为 1，因为外层只有一个
   PageContainer）。原名 elementCount 因为太容易被误当元素总数，已改名，
   并且**历史数据已迁移**——所有返回一律是 topLevelElementCount，
   不需要 `?? elementCount` 之类的兼容。
```

### 9.5 兼容字段

为了方便渐进迁移，旧位置仍保留：

```text
page_draft  → result.schema
page_modify → result.schema / result.diff
plan        → result.plan / result.planId / result.summary 文本
search      → result.citations
```

新代码请统一读 `result.agent.*`。

---

## 10. 页面修改快路径

简单修改**不需要重新走 Plan**，避免 20 秒规划开销。

```json
{
  "goal": "把标题改大一点",
  "pageId": "2116091024491933698",
  "pageSchema": {},
  "mode": "modify"
}
```

执行：

```text
modify_page
```

不会执行 `plan_page` / `confirm_plan` / `generate_page`。

返回：

```text
run.result.agent.kind = page_modify
run.result.agent.artifacts.schema = 新 Schema
run.result.agent.artifacts.diff   = 元素变更
```

### 10.1 版本冲突（仅 approve 时）

approve 前会比对：

```text
归一后的 当前页面 version == run.base_version（1.0.x 字符串，或旧整数按 1.0.N 归一）
```

不一致返回 `400 / 1200`：`页面已被修改，请刷新后重试`。

不传 `baseVersion` 则跳过（当前前端正是如此）。

### 10.2 强制整页重建

即使传了 `pageSchema`，也可以用 `mode: "create"` 强制走：

```text
plan_page → confirm_plan → generate_page
```

---

## 11. 知识检索与引用

### 11.1 引用结构

`plan` 结果的每条引用：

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
| `snippet` | 命中正文，压平空白后截断到 **241 字**（含 `…`） |
| `documentId` | 文档 ID，可用于跳文档详情 |
| `headingPath` | 章节路径，适合做次级标题 |
| `version` | 文档版本 |

推荐布局：

```text
第一行：documentTitle · headingPath（次要色）
第二行：snippet（正文，最多 2 行，超出省略）
右侧：  reason 或折叠在 tooltip
```

⚠️ 只有**新产生的 Plan** 有 `snippet`，历史 Plan 存的是旧结构。

### 11.2 pageId 过滤与回退

规划时若请求带 `pageId`，检索会先只查「关联到该页面」的文档：

```text
1. 按 pageId 过滤检索
2. 命中 0 条 → 去掉 pageId 重试一次（保留 moduleId 与自定义过滤）
3. 仍然 0 条 → 不给引用
```

对应 `warnings` 文案：

| 文案 | 含义 |
|---|---|
| `该页面未关联知识文档，已改用全库检索补充引用` | 回退成功，引用来自全库，相关度可能略低 |
| `未检索到相关知识文档，本次规划仅依据资源清单，字段名需人工核对` | **无任何文档依据，字段名是推测的** |
| `知识检索不可用（…），本次规划不含文档引用` | 检索服务异常 |

⚠️ 前两种容易混但含义完全不同：一个是"换了范围找到了"，一个是"根本没有"。

**必须展示 `warnings`**，尤其是第二种——它表示规划里的指标字段名、接口路径没有
文档支撑，用户确认规划前应当知情。

实测对比（同一页面，同一目标）：

```text
修复前：citations = 0，warnings = []      ← 静默无依据
修复后：citations = 7，warnings = ["该页面未关联知识文档，已改用全库检索补充引用"]
```

---

## 12. 空结果与失败判定

页面动作返回"成功"但产物不可用时，后端会判 `failed`，不会出现"成功但空白"：

| 情况 | status | error |
|---|---|---|
| schema 缺失 | `failed` | `页面生成结果缺失，请调整描述后重试` |
| `elements` 为空 | `failed` | `页面生成结果为空，请调整描述后重试` |

此时 `approval_required` 强制为 `false`，前端不应出现"应用到画布"。

```ts
// 不要只判断 status，还要判断有没有内容
const hasSchema = !!run.result?.agent?.artifacts?.schema?.elements?.length;
if (run.status === 'succeeded' && hasSchema) showApplyButton();
```

---

## 13. 意图识别与 mode

后端按目标里的动词决定走整页生成还是局部修改：

```text
新建 / 创建 / 从零 / 重新生成 / 整页 / 生成 / 开发 / 实现 / 搭建 / 填充 / 补全
  → plan_page → confirm_plan → generate_page

改 / 修改 / 调整 / 增加 / 删除 / 替换 / 优化 / 再 / 大一点 / 小一点 /
标题 / 按钮 / 颜色 / 样式
  → modify_page（要求已有页面上下文）

同时命中两类 → 以 create 为准（不会误改已有页面）
```

`mode` 可强制覆盖：

```text
mode=create → 一定走整页生成
mode=modify → 一定走局部修改
mode=auto   → 由后端判断（默认）
```

建议前端显式传 `mode`，减少歧义：

```ts
const mode = pageId ? 'modify' : 'create';   // 从编辑器发起 vs 新建
```

---

## 14. 保存与发布（当前不使用）

当前前端不调这两个接口：写页面走「应用到画布」+ 编辑器顶栏保存，发布走编辑器顶栏。
接口保留，此处仅作说明。

### 14.1 approve

```http
POST /api/agent/runs/{id}/approve
```

```json
{ "name": "营收总览草稿", "description": "Agent 生成", "pageId": null }
```

```text
有 pageId → 只更新该页面 Schema，name/description 不生效，不重命名
无 pageId → 新建页面，name 必填
```

⚠️ 更新当前页会覆盖工作副本 Schema，必须二次确认。

### 14.2 publish

```http
POST /api/agent/runs/{id}/publish
```

```json
{ "env": "prod" }
```

前置条件：`run.saved_page_id` 非空。权限由 Java 校验（`page:publish`）。

### 14.3 不调 approve 是否安全

```text
安全。Run 只产草稿，不产生任何页面写入。
free-ai 会落自己的会话与 Plan 草稿（Mongo free_ai），不影响页面。
```

---

## 15. 错误码

| HTTP | 业务 code | 场景 |
|---|---|---|
| 401 | 1002 | 缺少 Authorization / 无法识别用户身份 |
| 429 | 1200 | 单用户并发 Agent 任务已达上限（默认 **3** 个），等其中一个结束再试 |
| 404 | 1100 | Run 或会话不存在，或不属于当前用户 |
| 409 | 1200 | 无可取消任务（已结束，按成功处理即可） |
| 400 | 1200 | 没有可保存 Schema / 未保存草稿 / 版本冲突 |
| 422 | 1001 | 请求体校验失败（如 `goal` 为空） |
| 200 | 1200 | 规划/生成上游失败（在 `error` 字段） |
| 200 | 1003 | Java 权限不足（在 `error` 字段） |
| 200 | 5000 | Java 工具内部错误（在 `error` 字段） |

前端必须读响应 body 的 `code/message`，不要只看 HTTP 状态码。

> **并发上限（429 / 1200）**：一个用户最多同时跑 3 个 Agent 任务。闸门在进入 Agent 循环
> **之前**，超限不会创建 Run，也不会产生任何 SSE 事件——前端收到的是普通 JSON，不是流。
> 同一名额与编辑器里的 AI 生成共享：`free-ai` 侧 `ai.limits.max-streams-per-user` 也是 3，
> 所以用户同时开 2 个编辑器生成 + 3 个 Agent 时，Agent 的 `generate_page` 步骤仍可能因
> `1200 同时进行的 AI 生成已达上限（3 个）…` 失败。前端应在 429 时提示「当前有 3 个任务在跑，
> 请等待或取消其中一个」，并允许用户调用 `POST /api/agent/runs/{id}/cancel` 释放名额。

---

## 16. 推荐交互与判断代码

```text
输入目标
→ 开始 SSE（首轮带 pageSchema，后续轮只带 conversationId）
→ 展示步骤时间线（忽略 ping）
→ 完成后直接用 run.completed.data.result.agent
→ 展示 summary + warnings +（Plan 时）引用
→ 用户确认
→ 应用到画布（page_draft / page_modify 都支持）
→ 编辑器顶栏保存
```

按钮：

```text
开始
取消
应用到画布
查看改动（page_modify 时）
（可选）确认保存 / 发布
```

核心判断集中在一处：

```ts
const agent = run.result?.agent;
const kind = agent?.kind;
const summary = agent?.summary ?? {};
const artifacts = agent?.artifacts ?? {};

const canApply =
  run.status === 'succeeded' &&
  (kind === 'page_draft' || kind === 'page_modify') &&
  !!artifacts.schema?.elements?.length;

const showValidation = !!artifacts.validation;
const showDiff = kind === 'page_modify' && !!artifacts.diff;
const mustShowWarnings = (summary.warnings ?? []).length > 0;
const needsPolling = run.status === 'running';
```

---

## 17. 不需要改的

给前端省时间——这些**没变**：

| 项 | 说明 |
|---|---|
| 接口路径 | 全部未变 |
| 响应信封 `{code,message,data}` | 未变，`responseReturn:'data'` 继续有效 |
| SSE 帧解析方式 | `fetch` + `ReadableStream`，未变 |
| SSE 事件名 | 仍是 `run.started/step.completed/ping/run.completed/run.failed` |
| `run.failed` 的 runId | `data.runId` 继续有效（同时保留 `data.id`） |
| `pageId` 语义 | 未变 |
| 取消接口 | 未变，409 视为已结束 |
| `approve` / `publish` | 保留未删 |
| 身份头 | 仍只发 `Authorization`，不要发 `X-User-Id` |
| 多轮基线 | 仍在服务端继承上一轮 Schema，前端只需首轮传 `pageSchema` |

⚠️ 但有 **3 处必须确认**（不算"改代码"，但不确认会出问题）：

```text
1. 请求里 mode 的取值来源 —— 只能是 auto/create/modify，不能是空串
2. 是否有总超时（不是空闲超时）—— 若设了 240 秒要放宽到 420 秒以上
3. 是否处理 429 —— 并发上限 3，超限返回 429 + code 1200
```

---

## 18. 联调自测清单

```text
[ ] 登录拿 JWT
[ ] SSE 能收到 run.started（含 runId / conversationId）
[ ] 步骤时间线能追加，且不重复
[ ] 长任务（生成整页）全程不出现"连接中断"
[ ] 能收到并忽略 ping，不当作业务事件渲染
[ ] run.completed 后不再发 GET /runs/{id}，页面仍正常渲染
[ ] kind=page_draft 时能读到 artifacts.schema 并应用到画布
[ ] kind=page_modify 时能读到 artifacts.diff，且不显示"校验通过"
[ ] Plan 结果能展示 citations 的 snippet 正文（不再是空占位条）
[ ] 带 pageId 且页面未关联文档时，能看到"已改用全库检索"提示
[ ] warnings 在 UI 中可见（不被折叠或丢弃）
[ ] 会话详情能拿到 last_run_status 与每条消息的 run_id / kind / summary
[ ] 打开 2 轮以上的老会话：不报错（旧消息无 kind/summary）
[ ] 打开新一轮会话：气泡显示页名 + 区块名 + 校验状态
[ ] 点"查看这一轮结果"→ GET /runs/{run_id} → 能拿到 artifacts.schema
[ ] 中途关闭弹框 → 3 秒后 GET 该 run 为 cancelled，重开会话不再转圈
[ ] 失败时展示 run.error 原文，不显示"校验通过"
[ ] 生成结果为空时不出现"应用到画布"
[ ] cancel 返回 409 时按"已结束"处理
[ ] 请求"把标题改大一点"→ kind=page_modify，有 diff，也有 validation
[ ] 请求"新建一个页面…"→ kind=page_draft，有 validation
[ ] summary 里读 topLevelElementCount（历史数据已迁移，无需回退 elementCount）
[ ] 校验关闭场景下不把缺失的 validated 当 false
[ ] mode 只发 auto/create/modify（发 "" 或其它值会 422 + 1001）
[ ] 生成整页耗时 ~260s 时前端不被总超时掐断
[ ] 同时开 4 个任务时第 4 个收到 429 + code 1200，且提示文案可读
[ ] "我想看营收情况"这类说法现在会生成页面（kind=page_draft），不是只查指标
```

---

## 19. 已知限制与后续

### 当前限制

```text
1. SSE 无断线续传（中断后 GET 对账即可）
2. 管理员不能查看其他用户的 Run / 会话
3. 未保存的编辑器内容要在首轮通过 pageSchema 传一次
4. 不调 approve 时 Run 只产草稿，不写页面
5. 同步 POST /runs 无法取消（无 runId 可取消）
6. summary 是快照：会话消息里存的是当轮值，不会随后续改动变化
7. 单用户最多 3 个并发 Agent 任务（429），超限不排队；名额与编辑器 AI 生成共享
8. 会话软删后没有"回收站/恢复"端点（数据保留，需要时可加 restore）
9. 分组只支持一级，不支持嵌套
```

### 后端后续计划

```text
MCP 标准 OAuth2
SSE 断线续传（Last-Event-ID）
Agent 操作审计（独立审计页）
管理员查看全部 Run / 会话
会话软删的恢复端点（restore）
同步 /runs 的任务化
free-ai 页面场景转内部接口
Agent 转发 free-ai 文本 delta（改善感知速度）
```

### 数据侧建议

如果「从编辑器改当前页」是主场景，最根本的改善是**给页面补知识文档关联**。
页面关联了文档后，规划就能拿到高相关引用，不需要走全库回退。

---

## 20. 附录：实测数据

### 完整链路（经网关）

```text
goal   = 新建一个营收总览页面，包含筛选区、指标卡、趋势图和明细表
steps  = plan_page → confirm_plan → generate_page
status = succeeded
result.agent.kind = page_draft
summary = { pageName: 营收总览, blockCount: 4,
            blockNames: [筛选区, 指标卡, 趋势图, 明细表],
            topLevelElementCount: 1, validated: true, warningCount: 1 }
artifacts keys = [schema, validation]
```

### 页面修改快路径

```text
goal   = 把标题文字改成新标题（mode=modify，带 pageSchema）
steps  = modify_page
status = succeeded
kind   = page_modify
artifacts keys = [diff, schema, validation]
summary keys  = [blockCount, blockNames, diffCount, pageName,
                 topLevelElementCount, validated, errorCount, warningCount]
validation keys = [catalogCoverage, errors, validated, warnings]

approve → saved_page_id 有值，页面 title 已更新
```

### 断开收尾

```text
断开 SSE 3 秒后：
  run.status = cancelled
  run.error  = 客户端断开连接
  conversation.last_run_status = cancelled
  messages = 2（user + assistant）
```

### 心跳

```text
EVENTS = { run.started: 1, step.completed: 2, ping: 2 }
PING_TIMES = [15.1, 30.1]
PING_GAPS  = [15.0]
```

### 引用补全

```text
citation keys = [chunkId, documentId, documentTitle, headingPath,
                 reason, snippet, version]
snippet_chars = 241（含结尾 …）
```

### pageId 回退

```text
带 filters.pageId（页面无关联文档）→ chunks = 0
不带 filters                        → chunks = 8
修复后带 pageId                    → citations = 7 + 回退 warning
```
