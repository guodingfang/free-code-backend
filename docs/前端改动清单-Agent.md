# Agent 前端改动清单

> 面向前端：本文**只列需要你改 / 需要你知道的差异**，完整接口参考见
> [`前端对接-Agent服务.md`](./前端对接-Agent服务.md)。
> 所有结论均在网关 `http://192.168.9.147:8080` 上实测。
> 更新日期：2026-11-17

---

## 0. 一句话总结

```text
接口路径、请求体基本没变；
变的是：SSE 多了一个 ping 事件、run.completed 直接给全量、
会话历史消息多了 kind/summary/run_status、失败与中断有了明确语义。
```

必须改的只有 **4 处**（§1），其余是可选优化（§2）与兼容注意（§3）。

---

## 1. 必须改（4 处）

### 1.1 SSE 新增 `ping` 事件，必须容忍

后端每 **15 秒**发一帧心跳，防止长 step（plan 约 20s、generate 70–120s、含重试可达 240s）
被前端或中间代理误判断线。

```text
event: ping
data: {"code": 0, "message": "ok", "data": {}}
```

**你要做的**：

```ts
// 收到任何帧都应该重置空闲计时器
// ping 不作为业务事件渲染，直接忽略
switch (event) {
  case 'run.started': ...
  case 'step.completed': ...
  case 'ping': armIdle(); continue;   // ← 新增
  case 'run.completed': ...
  case 'run.failed': ...
}
```

如果你的解析器需要显式匹配事件名才能继续读流，**不处理 `ping` 会导致 stream 卡住**。

> 实测：`PING_TIMES=[15.1, 30.1]`，`PING_GAPS=[15.0]`。

---

### 1.2 `run.completed` 直接下发完整 AgentRun，不必再 GET

以前（文档旧版）写的是只回 `{id, status}`，实际一直是**完整 Run**。现在文档已改正。

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "id": "uuid",
    "status": "succeeded",
    "steps": [ ... ],
    "result": {
      "agent": { "kind": "page_draft", "summary": {}, "artifacts": { "schema": {} } }
    },
    "approval_required": true,
    "saved_page_id": null,
    "published": false
  }
}
```

**你要做的**：

```ts
// 删掉这次多余的往返
yield { type: 'completed', data: toAgentRun(payload.data) };
// 而不是 completed 之后再来一次 getAgentRunApi(runId)
```

保留 GET 仅用于「流中断对账」和「历史消息点开某一轮」。

---

### 1.3 会话历史消息新增 3 个字段，必须渲染

这是「历史只显示『已生成页面草稿，校验=True』」的修复。

`GET /api/agent/conversations/{id}` 的 `messages[]` 现在是：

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
    "elementCount": 1,
    "validated": true,
    "errorCount": 0,
    "warningCount": 1
  }
}
```

| 字段 | 用途 |
|---|---|
| `kind` | 决定气泡渲染哪种卡片，取值同 `result.agent.kind` |
| `summary` | **直接渲染**，不需要再拉 detail |
| `run_status` | 历史里区分成功 / 失败 / 中断 |

**你要做的**：

```ts
// 气泡优先用 summary，不要只显示 content
if (msg.summary?.pageName) {
  渲染卡片({
    标题: msg.summary.pageName,
    区块: msg.summary.blockNames,
    校验: msg.summary.validated,
    警告: msg.summary.warningCount,
  });
} else {
  渲染纯文本(msg.content);
}
```

`summary` 按 kind 不同而不同：

```text
page_draft / page_modify → pageName, blockCount, blockNames, elementCount,
                           validated, errorCount, warningCount,
                           diffCount（仅 page_modify）
plan                    → planId, confidence, sectionCount, citationCount,
                           openQuestionCount, riskCount
search                  → total, returned, fallback
components / metrics    → total
page                    → pageId, pageName, version, elementCount
```

⚠️ **升级前的旧消息没有这三个字段**，只有 `run_id` + 一句话。必须按「字段可能缺失」处理。
检测方式：

```ts
const hasStructured = msg.kind != null;
```

---

### 1.4 `page_modify` 的 kind 与校验语义

`kind` 现在是 **8 个**（旧文档写 7 个，漏了 `page_modify`）：

```text
page / search / components / metrics / plan / page_draft / page_modify / noop
```

两者都表示「产生了可应用的 PageSchema」，但：

| kind | artifacts.schema | artifacts.diff | artifacts.validation |
|---|---|---|---|
| `page_draft`（整页生成） | 有 | 无 | **有** |
| `page_modify`（局部修改） | 有 | **有** | **无** |

**你要做的**：

```ts
// 1. 两者都要允许「应用到画布」
const canApply = ['page_draft', 'page_modify'].includes(kind);

// 2. page_modify 不要显示"校验通过"
if (kind === 'page_modify') {
  提示('本次修改未做结构校验');
} else {
  展示 artifacts.validation;
}

// 3. page_modify 可以展示改动点
artifacts.diff = {
  added:    [{ id, type, name }],
  removed:  [{ id, type, name }],
  modified: [{ id, type, name }]
};
```

---

## 2. 建议改（体验优化）

### 2.1 用 `last_run_status` 决定轮询，而不是先 GET

`GET /api/agent/conversations/{id}` 多了顶层字段：

```json
{ "conversation": {}, "messages": [], "last_run_status": "succeeded" }
```

取值：`running` / `succeeded` / `failed` / `cancelled` / `null`。

```ts
if (detail.last_run_status === 'running') startPolling();
else renderReadonly(detail);
```

省掉「先拉一次 Run 才知道要不要轮询」的往返。

> 注意：`conversations/list` **不返回**该字段（避免列表逐条读 Run），需要时调详情。

### 2.2 中断 / 取消 / 崩溃现在都有明确终态

以前断流后 Run 会永远停在 `running`，前端只能干等。现在：

| 触发方式 | status | error |
|---|---|---|
| 前端断开 SSE（关弹框/切页/abort） | `cancelled` | `客户端断开连接` |
| 调 `POST /runs/{id}/cancel` | `cancelled` | `运行已取消` |
| 服务进程崩溃 | `failed` | `运行中断：服务重启或连接中断，请重新发起` |
| 业务失败 | `failed` | 具体原因，**保证非空** |

**你要做的**：

```ts
// 断流后 1 次 GET 对账即可，不会一直 running
const run = await getAgentRunApi(runId);
if (run.status !== 'running') stopPolling();

// 失败文案直接读 run.error，不要再用「可以调整描述后重试」兜底
message = run.error ?? '执行失败';
```

`cancel` 返回 409 表示「已经是终态」，视为成功即可。

### 2.3 生成结果为空时是 `failed`，不是"成功但空白"

后端已加判定，不会再出现 `succeeded` + 空 schema：

```text
schema 缺失   → failed，error = 页面生成结果缺失，请调整描述后重试
elements 为空 → failed，error = 页面生成结果为空，请调整描述后重试
```

此时 `approval_required = false`。

```ts
// 不要只判断 status，还要判断有没有 schema
const hasSchema = !!run.result?.agent?.artifacts?.schema?.elements?.length;
if (run.status === 'succeeded' && hasSchema) showApplyButton();
```

### 2.4 步骤 `detail` 会带重试信息

```text
null              → 一次成功
"重试 1 次后成功"  → 上游瞬时故障，后端已自动重试
"尝试 2 次"        → 重试后仍失败
```

后端会对 `plan_page` / `confirm_plan` / `modify_page` 自动重试 **1 次**（仅瞬时故障，
如「连接失败/超时/繁忙」）。

**你要做的**：

```ts
// 1. 不要自己再重试 plan，会变成双倍耗时
// 2. 可以把 detail 显示成"已自动重试"的小标记
// 3. generate_page 不重试，失败就是失败
```

### 2.5 `run.started` 带回 `conversationId`

```json
{
  "code": 0,
  "message": "ok",
  "data": { "runId": "uuid", "goal": "...", "conversationId": "uuid 或 null" }
}
```

后端目前**不会**在未传会话时自动建会话（值原样回传），所以这条主要用于校验：
如果 `data.conversationId` 与你请求的一致，可以确认会话已生效。

---

### 2.6 引用行现在有正文了（snippet）

**问题**：Plan 引用的每条 citation 只有 `chunkId / documentTitle / reason`，前端渲染成
「文档标题 · 命中理由」，看起来像空占位条。

**根因**：模型只被要求回 chunkId + 标题 + 理由，不回正文；而检索侧本来有正文。

**已修**：后端用检索结果补齐每条引用。

```json
{
  "chunkId": "2119673120003121154",
  "documentId": "2119673119680159745",
  "documentTitle": "营收总览-指标口径",
  "headingPath": "营收总览指标口径 > 1. 指标清单",
  "version": 1,
  "reason": "指标清单表格，给出 5 个指标的 code、名称、单位、粒度与计算方式",
  "snippet": "|code|名称|单位|粒度|计算方式| |---|---|---|---|---| |REV_TOTAL_FEE|持仓总电费|元|month|remote| …"
}
```

新增字段：

| 字段 | 说明 |
|---|---|
| `snippet` | 命中正文，**压平空白 + 截断到 241 字**（含结尾 `…`） |
| `documentId` | 文档 ID，可用于跳文档详情 |
| `headingPath` | 章节路径，适合做次级标题 |
| `version` | 文档版本 |

`reason` 保持不变（模型给的理由）。

**你要做的**：不需要改代码。之前已经支持读 `snippet`，现在有值了。
建议布局：

```text
第一行：documentTitle · headingPath（次要色）
第二行：snippet（正文，最多 2 行，超出省略）
右侧：  reason 或折叠在 tooltip
```

⚠️ 生效范围：**新产生的 Plan**。历史 Plan 的 citation 存的是旧结构，没有 snippet。

### 2.7 引用为空时的提示变了

带 `pageId` 规划时，如果该页面**没有关联任何知识文档**，后端会：

```text
1. 先用 pageId 过滤检索（0 命中）
2. 自动去掉 pageId 再检索一次（全库）
3. 拿到引用后，在 warnings 里告知
```

`warnings` 新增两种文案：

| 文案 | 含义 |
|---|---|
| `该页面未关联知识文档，已改用全库检索补充引用` | 回退成功，引用来自全库，相关度可能略低 |
| `未检索到相关知识文档，本次规划仅依据资源清单，字段名需人工核对` | 全库也没有，**字段名是模型推测的** |

**你要做的**：把 `warnings` 展示出来（不要只放在折叠区或直接丢弃）。

第二种尤其重要——它意味着 Plan 里的指标字段名、接口路径没有文档依据，
用户在确认规划时就该看到这个风险。

**实测对比**（同一个页面，同一条目标）：

```text
修复前：citations = 0，warnings = []          ← 静默无依据
修复后：citations = 7，warnings = ["该页面未关联知识文档，已改用全库检索补充引用"]
```'

## 3. 兼容与注意事项

### 3.1 请求体：`/stream` 与 `/runs` 完全同构

实测 OpenAPI：两者都指向 `AgentRunRequest`。

```json
{
  "goal": "必填，1–4000 字符",
  "pageId": "可选",
  "pageSchema": "可选，编辑器当前未保存内容",
  "baseVersion": "可选，仅 approve 校验用",
  "mode": "auto | create | modify，默认 auto",
  "conversationId": "可选"
}
```

**只有 `goal` 必填**。多轮和快路径都走 `/stream`，不需要改走 `POST /runs`。

```ts
// 首轮
{ goal, pageId, pageSchema, mode: 'create', conversationId }
// 后续轮
{ goal, conversationId, mode: 'modify' }   // pageSchema 由后端从上一轮结果继承
```

### 3.2 `baseVersion` 与 `approve`

`baseVersion` **只在 approve 时校验**，`/stream` 和 `/runs` 阶段不校验。

```text
不传 → 跳过冲突校验，不会报错
传了 → approve 时比对「当前页面 version == run.baseVersion」
```

你们目前不调 `approve`（写页面走编辑器顶栏保存），所以**继续不传是安全的**。

若将来启用 approve：

```text
更新已有页面 → 只传 pageId，name/description 不生效，不会重命名
新建页面     → 传 name/description
```

### 3.3 `runs/list` 返回的是瘦身版

```json
{
  "code": 0,
  "data": {
    "list": [
      {
        "id": "uuid",
        "status": "succeeded",
        "result": {
          "agent": { "kind": "page_draft", "summary": { ... } }
        }
      }
    ],
    "total": 54,
    "page": 1,
    "pageSize": 20
  }
}
```

**不含** `result.agent.artifacts`（无 schema / plan 全文）。需要完整结果请用
`GET /runs/{id}`。

你们已经改用会话列表，这个接口不用也没关系；但**不要再假设** list 里有完整 result。

### 3.4 `conversations/list` 响应形状（确认项）

```json
{
  "code": 0,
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
total      number，不是字符串
updated_at 每轮 Run 结束都会更新，可直接用于左栏排序
list       不含 last_run_status
```

### 3.5 身份头：前端**不用改**

后端原先会自己解码 JWT 取 `sub` 当身份（不验签），这是个越权漏洞，已修。

现在的信任模型与 Java 服务一致：

```text
浏览器 → free-gateway → 校验 JWT → 剥离客户端 X-User-Id → 注入真实 X-User-Id → free-agent
```

**前端仍然只发 `Authorization`，不要自己发 `X-User-Id`**（网关会剥掉）。

验证：直连 8085 且只带伪造 JWT → `401`。

### 3.6 旧数据没有新字段

```text
升级前的 Run  → result 里没有 agent，list 里 result = null
升级前的消息  → 没有 kind / summary / run_status
```

前端必须容错：

```ts
const kind = run.result?.agent?.kind ?? null;
const structured = msg.kind != null;
```

---

## 4. 不需要改的（省点时间）

| 项 | 说明 |
|---|---|
| 接口路径 | 全部未变 |
| 响应信封 `{code,message,data}` | 未变，`requestClient` 的 `responseReturn:'data'` 继续有效 |
| SSE 帧解析方式 | `fetch` + `ReadableStream`，未变 |
| `run.failed` 的 runId | `data.runId` 继续有效（同时保留 `data.id`） |
| `pageId` 语义 | 未变 |
| 取消接口 | 未变，409 视为已结束 |
| `approve` / `publish` | 你们不调，接口保留未删 |

---

## 5. 联调自测清单

```text
[ ] 长任务（生成整页）全程不出现"连接中断"，且能看到 ping 被忽略
[ ] run.completed 后不再发 GET /runs/{id}，页面仍正常渲染
[ ] 打开 2 轮以上的老会话：不报错（旧消息无 kind/summary）
[ ] 打开新一轮会话：气泡显示页名 + 区块名 + 校验状态
[ ] 点"查看这一轮结果"→ GET /runs/{run_id} → 能拿到 artifacts.schema
[ ] 中途关闭弹框 → 3 秒后 GET 该 run 为 cancelled，重新打开会话不再转圈
[ ] 请求"把标题改大一点"→ kind = page_modify，有 diff，无 validation
[ ] 请求"新建一个页面…"→ kind = page_draft，有 validation
[ ] 失败时展示 run.error 原文，不显示"校验通过"
[ ] Plan 引用行显示 snippet 正文（不再是空占位条）
[ ] 带 pageId 规划且页面未关联文档时，能看到"已改用全库检索"提示
[ ] 生成结果为空时（可用极端描述触发）不出现"应用到画布"
```

---

## 6. 已知限制（不用试了）

```text
1. page_modify 不做 PageSchema 结构校验（artifacts.validation 不存在）
2. SSE 无断线续传（中断后用 GET 对账即可）
3. 会话不支持重命名 / 删除
4. 管理员不能查看其他用户的 Run / 会话
5. 未保存的编辑器内容要在首轮通过 pageSchema 传一次，后续轮由后端继承
```

---

## 7. 改动优先级

```text
P0  ping 事件处理            → 不处理会导致长任务流卡住
P0  run.completed 直接用      → 避免多余往返 + "详情加载失败"
P0  历史消息渲染 summary      → 这是本次核心体验修复
P0  page_modify 的校验文案    → 避免误导用户"没校验=没问题"
P1  last_run_status 轮询判断
P1  中断/失败文案读 run.error
P2  步骤 detail 重试标记
```
