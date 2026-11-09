# AI 能力前端对接文档（free-ai）

> 面向编辑器前端（Vue3 + TS）。后端服务：`free-ai`，统一经网关访问。
> 接口实现在 `free-ai/src/main/java/com/free/ai/controller/`，后端设计见 `docs/AI大模型服务设计文档.md`。
> 最后更新：2026-11-02，已按当前 `free-ai` 代码核对事件字段、错误文案与配额行为。
>
> **一句话概括**：`POST /api/ai/chat/stream` 用 `fetch` 发请求，后端以 SSE 逐段返回
> 「思考过程 + JSON 文本」，最后一帧 `done` 带上解析好的结果：
> 页面场景是完整 PageSchema，结构化场景是各场景自己的对象/数组。前端必须校验后再应用。

---

## 目录

1. [接入前必读](#1-接入前必读)
2. [环境与鉴权](#2-环境与鉴权)
3. [能力探测](#3-能力探测)
4. [AI 场景调用（页面 + 结构化）](#4-ai-场景调用页面--结构化)
5. [SSE 事件协议](#5-sse-事件协议)
6. [前端流式解析示例](#6-前端流式解析示例)
7. [结果校验与应用](#7-结果校验与应用)
8. [会话历史](#8-会话历史)
9. [错误处理与重试](#9-错误处理与重试)
10. [状态机与 UI 建议](#10-状态机与-ui-建议)
11. [curl 联调示例](#11-curl-联调示例)
12. [常见坑](#12-常见坑)
13. [TypeScript 类型参考](#13-typescript-类型参考)

---

## 1. 接入前必读

### 1.1 这个能力能做什么

| 场景代码 | 用途 | 结果 `done.result.schema` |
| --- | --- | --- |
| `page_generate` | 从自然语言生成**完整** PageSchema | PageSchema 对象 |
| `page_modify` | 在当前页面基础上修改，返回**完整** PageSchema | PageSchema 对象 |
| `api_generate` | 生成接口配置 | `{ api, explanation }` |
| `structure_generate` | 生成表格列 / 图表系列 | `{ columns }` 或 `{ grids }` |
| `mock_generate` | 生成 Mock 数据 | 对象或数组（数据本体） |
| `contract_generate` | 补全接口契约字段说明 | `{ notes, pagination?, explanation }` |
| `copy_generate` | 生成页面文案 | `{ items, explanation }` |
| `action_generate` | 生成事件动作 | `{ actions, explanation }` |
| `variable_generate` | 生成页面变量 | `{ variables, explanation }` |
| `dict_generate` | 生成页面字典 | `{ dicts, explanation }` |
| `page_diagnose` | 页面体检 AI 诊断 | `{ summary, findings }` |
| `style_generate` | 生成样式集 Token | `{ name, description, code?, mode, tokens }` |

页面场景要求 `context.pageSchema`；其余 10 个结构化场景使用各自的 context 字段（见 §4.3），
**不要求 pageSchema**。前端清单里每个场景还有若干候选 code，后端当前注册的是每个场景的第一个候选值；
前端匹配时按 `scenes[].code` 精确匹配即可。

### 1.2 三个硬性约束

1. **必须用 `fetch` + `ReadableStream`，不能用 `EventSource`。**
   `EventSource` 只能 GET、不能设置 `Authorization`、不能发 POST。
2. **成功响应不是 JSON `R`，而是 `text/event-stream`。**
   但**流开始前**的参数/配额/未配置错误仍然是普通 JSON `R`（HTTP 200）。
   必须按 `Content-Type` 分流。
3. **AI 返回的 schema 不可信。** `done.result.validated` 恒为 `false`；
   后端不校验元素结构、组件类型、id 唯一性。**前端应用/保存前必须校验**。
   结构化场景同样如此：id（`issueId` / `targetId` / `elementId` / `apiId`）必须由前端回查输入。

### 1.3 链路

```text
浏览器 fetch(POST, Authorization)
  → free-gateway:8080   （JWT 鉴权；/api/ai/** 路由，超时放宽到 240s）
  → free-ai:8083        （SSE；Mongo 存会话；Redis 限额/单用户单流）
  → 内网 LLM 网关        （不经过浏览器，密钥不会下发前端）
```

---

## 2. 环境与鉴权

### 2.1 Base URL

| 环境 | Base URL |
| --- | --- |
| 本地 | `http://localhost:8080` |
| 其它 | 按部署的网关地址，与其它 `/api/*` 接口一致 |

请求路径**已经包含** `/api`，例如：

```text
POST {baseURL}/api/ai/chat/stream
GET  {baseURL}/api/ai/config
```

### 2.2 鉴权

所有 AI 接口都需要：

```http
Authorization: Bearer <accessToken>
```

- `accessToken` 来自 `POST /api/auth/login`（或 refresh；登录响应里字段名是 `data.token`）。
- 前端**绝不接触**上游模型密钥；密钥只在 free-ai 服务端。
- 网关会剥离客户端伪造的 `X-User-Id`，用户身份以 JWT 为准。
- CORS 由网关 `cors.allowed-origins` 控制；若浏览器报 403 且 body 为空，先查 CORS 配置。

### 2.3 统一响应信封（非 SSE 接口）

```ts
interface R<T> {
  code: number
  data: T
  message: string
}
```

- **HTTP 状态码恒为 200**，业务成败看 `code`。
- 常见 `code`：`0` 成功 / `1001` 参数错误 / `1002` 未认证 / `1003` 无权限 /
  `1100` 不存在 / `1200` 业务校验失败 / `5000` 服务端异常。
- `1002`：先刷新 token 再重试；刷新失败则登出。

---

## 3. 能力探测

页面加载或打开 AI 面板时调用，用于决定是否展示入口、展示哪些场景与限额。

```http
GET {baseURL}/api/ai/config
```

响应：

```json
{
  "code": 0,
  "data": {
    "enabled": true,
    "reason": null,
    "provider": "chat-completions",
    "defaultModel": "deepseek-flash",
    "models": ["deepseek-flash", "deepseek-v4-pro", "deepseek-v4-flash"],
    "scenes": [
      { "code": "page_generate", "name": "页面生成", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 131072 },
      { "code": "page_modify", "name": "页面修改", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 131072 },
      { "code": "api_generate", "name": "接口/数据源生成", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 12288 },
      { "code": "structure_generate", "name": "组件结构生成", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 8192 },
      { "code": "mock_generate", "name": "Mock 数据生成", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 8192 },
      { "code": "contract_generate", "name": "接口契约补全", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 8192 },
      { "code": "copy_generate", "name": "页面文案生成", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 8192 },
      { "code": "action_generate", "name": "事件动作生成", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 8192 },
      { "code": "variable_generate", "name": "变量生成", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 8192 },
      { "code": "dict_generate", "name": "字典生成", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 8192 },
      { "code": "page_diagnose", "name": "页面诊断", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 12288 },
      { "code": "style_generate", "name": "样式集生成", "model": "deepseek-flash", "jsonMode": true, "maxTokens": 8192 }
    ],
    "stream": {
      "heartbeatSeconds": 15,
      "timeoutSeconds": 180,
      "throttleEnabled": true,
      "chunkChars": 3,
      "intervalMs": 20,
      "maxExtraDelayMs": 15000
    },
    "limits": {
      "maxInputChars": 60000,
      "maxContextBytes": 131072,
      "dailyRequests": 200,
      "dailyTokens": 2000000
    }
  },
  "message": "成功"
}
```

处理建议：

```ts
const config = await getAiConfig()
if (!config.enabled) {
  // 隐藏/禁用 AI 入口，展示 config.reason（例如“未配置 AI_API_KEY”）
}
```

- 该接口不返回密钥。
- `enabled=false` 时，流接口会返回 JSON `1200`。`reason` 只有两种取值：
  `"AI 功能已禁用"`（`ai.enabled=false`）或 `"未配置 AI_API_KEY"`（缺少密钥）；
  `enabled=true` 时 `reason` 为 `null`。
- `scenes` 始终返回已注册的 15 个场景（即使 `enabled=false`），前端可直接用它渲染场景清单。
- `models` 是服务端允许的模型清单；**请求体不接受 `model`**，每个场景实际用哪个模型看 `scenes[].model`，
  生成完成后可用 `done.model` 展示。
- `limits` 是服务端当前配置，前端只用于提示，不要自己据此拦截。
- 日配额按自然日计数（每发起一次通过校验的请求记 1 次，流结束时累加 token），
  Redis key 在**次日 02:00 左右**过期重置；额度耗尽时流前返回 `1200`。

---

## 4. AI 场景调用（页面 + 结构化）

```http
POST {baseURL}/api/ai/chat/stream
Content-Type: application/json
Authorization: Bearer <accessToken>
```

> **不要**给请求设置 `Accept: text/event-stream`，保持 fetch 默认（`*/*`）即可。
> 这样流开始前的错误才能按 JSON 返回，而不是 406。

### 4.1 通用请求体

```json
{
  "conversationId": "可选；首次不传",
  "scene": "page_generate",
  "message": "生成一个设备总览页面，顶部 4 个指标卡，下面一个折线图",
  "pageId": "可选；页面场景缺省取 context.pageSchema.pageId",
  "context": {}
}
```

字段说明：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `conversationId` | 否 | 不传则新建会话；**从 `meta.conversationId` 拿到后保存**，后续同一会话带上 |
| `scene` | 是 | 必须是 `/api/ai/config` 的 `scenes[].code` 之一；必须与会话创建时的 scene 一致 |
| `message` | 是 | 用户指令；1–60000 字符；诊断等场景可以是前端给的默认短指令 |
| `pageId` | 否 | 页面 ID；页面场景缺省从 `context.pageSchema.pageId` 取 |
| `context` | 是 | JSON 对象；页面场景必须含 `pageSchema`，结构化场景见 §4.3 |

限制与流前校验（全部返回普通 JSON `R`，不会建立 SSE 流）：

- `message` 超过 `limits.maxInputChars`（默认 60000）→ `1001 message 超过长度上限`。
- `context` 序列化后超过 `limits.maxContextBytes`（默认 128KB）→ `1001 上下文超过 {N} 字节上限`。
- 页面场景缺 `context.pageSchema` 或它不是 JSON 对象 → `1001 context.pageSchema 必须是 JSON 对象`。
- `scene` 未注册 → `1001 不支持的 AI 场景: {code}`。
- 会话归属校验在配额之前：会话不存在/非本人 → `1100 会话不存在`；
  `scene` 与会话创建时不一致 → `1200 会话场景与请求场景不一致`。
- 同一用户同时只能有一条流：第二条 → `1200 上一条 AI 请求仍在生成，请稍后再试`。
- 单实例并发流达到上限（默认 50）→ `1200 AI 服务繁忙，请稍后再试`。
- 当日请求/Token 额度用完 → `1200 今日 AI 额度已用完，请明天再试或联系管理员`。
- AI 未启用 → `1200 AI 功能已禁用`；未配置密钥 → `1200 AI 服务未配置密钥`。
- `context` 里除页面场景固定字段外的任意顶层字段都会被保留并原样发给模型，
  所以可以在 `context` 里放 `apiDraftSchema`、`mockSchema`、`targets` 等场景字段。

### 4.2 页面生成/修改

字段说明（仅页面场景）：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `context.pageSchema` | 是 | 当前/空白 PageSchema，必须是 JSON 对象；**用编辑器当前状态（含未保存修改）** |
| `context.selectedElementId` | 否 | 选中元素 id；`page_modify` 时传了才优先只改子树 |
| `context.componentCatalog` | 否 | 可用组件 `[{type,name}]`；传了模型应只用这些类型 |
| `context.schemaContract` | 否 | 前端补充的结构说明，作为资料；不要放密钥/隐私 |
| `context.locale` | 否 | 默认 `zh-CN`；可传 `en-US` 等 |

请求示例：

```json
{
  "scene": "page_generate",
  "message": "生成一个设备总览页面",
  "context": {
    "pageSchema": {
      "pageId": "1001",
      "pageName": "设备总览",
      "config": {},
      "events": [],
      "apis": {},
      "variables": [],
      "elements": [],
      "elementsMap": {},
      "dicts": {},
      "version": 1
    },
    "componentCatalog": [{ "type": "Card", "name": "卡片" }],
    "locale": "zh-CN"
  }
}
```

### 4.3 结构化场景（10 个）

这 10 个场景**不要求 `context.pageSchema`**，按各自 context 字段发送即可；后端把 `context`
整体序列化给模型，并解析模型输出的 JSON 到 `done.result.schema`：

| `scene` | context 关键字段 | `result.schema` |
| --- | --- | --- |
| `api_generate` | `apiDraftSchema`、`currentApi`、`pageVariables`；管理端数据源：`dataSourceSchema`、`existingDataSources`、`modules`、`currentDataSource` | 页面接口：`{ api, explanation }`；数据源：单个 `{ code, name, sourceType, ... }` |
| `structure_generate` | `structureSchema`（`target=table/chart`）、`current`、`sample`、`responseContract` | `{ columns }` 或 `{ grids }` |
| `mock_generate` | `mockSchema`、`api`、`requestArgs`、`responseContract`、`pagination`、`currentMock`、`sample` | 对象或数组（数据本体） |
| `contract_generate` | `contractSchema`、`pageName`、`api`、`responseIsArray`、`paths`、`sample` | `{ notes, pagination?, explanation }` |
| `copy_generate` | `copySchema`、`pageName`、`targets[{targetId,...}]` | `{ items, explanation }` |
| `action_generate` | `actionSchema`、`element`、`event`、`currentActions`、`apis`、`variables` | `{ actions, explanation }` |
| `variable_generate` | 页面：`variableSchema`、`pageName`、`existingVariables`、`fields`；管理端：`existingVariables[{code,name,valueType,...}]`、`modules`、`currentVariable` | 页面：`{ variables, explanation }`；管理端：单个 `{ code, name, valueType, value, ... }` |
| `dict_generate` | 页面：`dictSchema`、`pageName`、`existingDicts`、`fields`；管理端：`existingDicts[{dictType,dictTypeName,remark,...}]`、`modules`、`currentDict` | 页面：`{ dicts, explanation }`；管理端：单个 `{ dictType, dictTypeName, remark?, items, ... }` |
| `page_diagnose` | `diagnoseSchema`、`page`、`issueTotal`/`issueTruncated`、`issues`、`runtime` | `{ summary, findings }` |
| `style_generate` | `styleSetSchema`、`currentStyleSet` | `{ name, description, code?, mode, tokens }` |

> **复用同一 code 的管理端场景**：`api_generate`（数据源管理）、`variable_generate`（变量管理）、
> `dict_generate`（数据字典）与页面侧共用 code，但结果形状不同。后端按 context 判断模式
> （出现 `dataSourceSchema` / `currentVariable` / `currentDict` / `modules` 等即管理端），
> 前端按入口自行归一即可。

示例（文案生成）：

```json
{
  "scene": "copy_generate",
  "message": "为页面标题和刷新按钮生成文案",
  "context": {
    "pageName": "设备总览",
    "targets": [
      { "targetId": "t1", "elementId": "el_title", "elementType": "Text", "path": "props.text", "field": "text", "current": "" }
    ]
  }
}
```

前端需要注意：

- `result.schema` 对结构化场景就是**场景结果对象**，不是 PageSchema；
  `mock_generate` 可能是数组。先按 `scene` 选择对应的归一函数。
- `result.validated` 仍恒为 `false`。`issueId` / `targetId` / `elementId` / `apiId`
  必须回查输入，对不上的条目丢弃或标记“需确认”。
- `contract_generate` 是**合并语义**：只应用 `notes[].path` 命中现有字段树的条目；
  路径必须逐字匹配（数组元素写作 `list[].field`），不能新建字段。
- `action_generate` 不做事后兜底：没有可解析 JSON，或动作里的 `apiId` / 变量名都对不上时，
  前端应直接报错，不要猜。
- `style_generate` 的 `tokens` key 必须来自样式集词表；只应用非默认 Token。

### 4.4 修改场景

```json
{
  "conversationId": "6adf...",
  "scene": "page_modify",
  "message": "把这个标题改成 Hello World，并换成主色",
  "pageId": "1001",
  "context": {
    "pageSchema": { "...": "当前完整页面" },
    "selectedElementId": "el_heading_1",
    "locale": "zh-CN"
  }
}
```

- 有 `selectedElementId`：模型优先只改该元素及必要子元素。
- 没有：模型按整页指令修改，但仍应保留无关部分。
- 前端仍应准备处理「模型改了预期之外的元素」；应用前可做 diff/提示。

### 4.5 请求不要做的事

- 不要在请求体里传 `model` / `temperature` / `maxTokens`：后端不接受，scene 配置为准。
- 不要传 `userId`：用户身份只认网关注入的 `X-User-Id`。
- 不要把上游 API Key 放进任何前端请求。
- 不要在 `pageSchema` / `schemaContract` / 结构化场景 context 里放密钥、令牌、个人隐私——
  这些内容会发送给模型。

### 4.6 先规划后生成（Plan → 确认 → 生成）

> 前端需要配合改造的范围、Plan 卡片交互、校验结果分流与自测清单，见
> `docs/archive/P1前端配合说明.md`；本节只保留协议与字段。

推荐用于「整页新建」：先生成可评审的规划，用户确认后再生成 PageSchema。三个接口都是普通 JSON
（生成除外，生成沿用 SSE 协议）。

```text
POST /api/ai/page/plan        → 返回 Plan + planId（同步，可能耗时数十秒）
   ↓ 用户在前端编辑 / 评审
POST /api/ai/page/plan/confirm（或 /plan/reject）
   ↓
POST /api/ai/page/generate    → SSE，scene=page_generate_from_plan
```

#### 步骤 1：生成 Plan

```http
POST {baseURL}/api/ai/page/plan
Content-Type: application/json
Authorization: Bearer <accessToken>

{
  "message": "做一个交易分析页，顶部指标卡，下面电量趋势折线图",
  "conversationId": "可选；用于带历史，不新建会话",
  "context": {
    "pageId": "1001",
    "moduleId": "可选",
    "pageSchema": { "可选，修改已有页面时传" },
    "knowledgeFilters": { "可选，原样传给知识检索" },
    "componentCatalog": [ { "type": "LineChart", "name": "折线图" } ],
    "locale": "zh-CN"
  }
}
```

响应 `R<PagePlanVO>`：

| 字段 | 说明 |
| --- | --- |
| `planId` | 草稿 ID；确认 / 生成时使用，7 天过期，按用户隔离 |
| `summary` / `sections` / `risks` / `openQuestions` / `confidence` | 可直接渲染的规划字段 |
| `citations` | 已校正的引用：只保留知识检索结果中真实存在的 `chunkId` |
| `plan` | 完整 Plan JSON；**确认时原样（或编辑后）回传** |
| `warnings` | 降级提示，例如知识检索不可用、组件目录不可用、丢弃了未知引用 |
| `mode` / `vectorUsed` / `fallback` | 本次知识检索实际使用的模式 |

- 未返回 `sections` 视为模型失败：`1200 模型返回的规划缺少 sections，请重试`，不落脏草稿。
- 知识检索不可用不会失败，只会在 `warnings` 中提示，本次 Plan 不含文档引用。
- `conversationId` 只用于取历史；Plan 本身不创建会话。生成时再创建或复用会话。

#### 步骤 2：确认或驳回

```jsonc
// POST /api/ai/page/plan/confirm
{ "planId": "674...", "plan": { /* 用户编辑后的完整 Plan */ } }

// POST /api/ai/page/plan/reject
{ "planId": "674..." }
```

响应 `R<{ planId, status }>`，`status` 为 `confirmed` / `rejected`。确认接口会覆盖草稿里的 Plan；
生成时若只传 `planId`，读取的就是这里保存的版本。草稿不存在或非本人 → `1100 规划草稿不存在`。

#### 步骤 3：按 Plan 生成（SSE）

```http
POST {baseURL}/api/ai/page/generate
Content-Type: application/json
Authorization: Bearer <accessToken>

{
  "planId": "674...",
  "plan": { "可选；传了就优先用请求里的 Plan" },
  "conversationId": "可选；复用页面会话，缺省新建",
  "pageId": "1001",
  "pageSchema": { "当前页面或空结构；不传时后端用最小空 PageSchema" },
  "componentCatalog": [ ... ],
  "message": "可选；缺省为「请按已确认的规划生成完整 PageSchema」",
  "locale": "zh-CN"
}
```

- `planId` 与 `plan` 至少传一个；都没有 → `1001`。
- 场景固定为 `page_generate_from_plan`，SSE 事件集合不变（`meta/reasoning/delta/ping/done/error`）。
- `done.result` 在原有字段之外新增：
  - `validated`：页面场景真实校验结果（结构 + 引用通过才为 `true`）；
  - `validation`：`{ validated, errors[], warnings[], catalogCoverage }`，错误码见 §7.6；
  - `repairRounds`：本次自动修复轮数（0 或 1）。
- 校验出现 errors 时，后端最多自动修复 **1 轮**（受总 180s 预算限制）；修复后重新校验。
  若仍有 errors，`validated=false`，前端应展示 `validation.errors` 并要求用户确认后再应用。
- 截断（`truncated=true`）时不会触发修复，也不会自动应用。

---

## 5. SSE 事件协议

### 5.1 响应头

```http
HTTP/1.1 200 OK
Content-Type: text/event-stream;charset=UTF-8
Cache-Control: no-cache, no-transform
X-Accel-Buffering: no
Connection: keep-alive
```

### 5.2 事件顺序

```text
meta → (reasoning | delta | ping)* → done
                                   ↘ error（失败时）
```

- `meta` 一定是第一个事件。
- `ping` 每 15s 一次，只是保活，**可能插在任意两个 `delta` 之间**，忽略即可。
- `done` / `error` 是终止事件，只会出现一个。
- 客户端主动断开时，服务端不发终止事件（本地按“已停止”处理）。

### 5.3 事件字段

#### `meta`

```json
{
  "conversationId": "6adf1c240a584354bf39797c",
  "userMessageId": "6adf1c240a584354bf39797d",
  "assistantMessageId": "6adf1c240a584354bf39797e",
  "scene": "page_generate",
  "model": "deepseek-v4-pro",
  "promptVersion": "398d73685970",
  "startedAt": "2026-10-26T09:23:48.923Z",
  "resultTrusted": false
}
```

- **收到后立刻保存 `conversationId`**（首次请求它就是新会话 id）。
- `assistantMessageId` 可用于把流式气泡和历史消息对应起来。
- `startedAt` 是带 `Z` 的 UTC 时间。

#### `reasoning`

```json
{ "content": "我们需要生成..." }
```

- 上游思考过程增量，可能很多、很长。
- 建议折叠展示（「思考中…」），不要拼进最终答案。
- 内容不保证完整，也不会持久化（历史接口只返回 `reasoningChars`）。

#### `delta`

```json
{ "content": "{\"pageId\":" }
```

- 最终答案增量；页面场景里是一段段 JSON 文本。
- 后端默认会把上游快速到达的内容重新切片，按 `chunkChars / intervalMs`（默认约 150 字符/秒）
  匀速下发，前端直接追加即可获得逐字效果；`/api/ai/config` 的 `stream.throttleEnabled` 可探测是否开启。
- 为了让总耗时可控，单个流累计额外延迟超过 `maxExtraDelayMs` 或积压过多时会一次性下发剩余内容，
  因此大结果（例如整页 PageSchema）后期仍可能是成块到达，前端不要假设每帧只有几个字符。
- 前端**先累积原始文本**，不要在每帧尝试 `JSON.parse`。
- 可以在 UI 上实时显示，但最终以 `done.result` 为准。

#### `ping`

```json
{}
```

- 每 15s 一次；忽略。
- 若超过约 45s 没收到任何事件（含 ping），可认为连接异常，前端可主动 abort 并提示。

#### `done`

```json
{
  "conversationId": "6adf1c240a584354bf39797c",
  "messageId": "6adf1c240a584354bf39797e",
  "finishReason": "stop",
  "content": "{\"type\":\"full\",\"schema\":{...},\"explanation\":\"...\"}",
  "result": {
    "type": "full",
    "schema": { "pageId": "1001", "elements": [], "elementsMap": {} },
    "explanation": "新增了 4 个指标卡和 1 个折线图",
    "warnings": [],
    "parseOk": true,
    "validated": false,
    "schemaBytes": 12345,
    "schemaHash": "0123456789abcdef"
  },
  "usage": {
    "promptTokens": 1506,
    "completionTokens": 1328,
    "totalTokens": 2834,
    "estimated": false
  },
  "durationMs": 25500,
  "truncated": false,
  "truncatedMessage": null,
  "reasoningChars": 4551,
  "model": "deepseek-v4-pro",
  "upstreamModel": "deepseek-v4-pro"
}
```

关键字段：

| 字段 | 说明 |
| --- | --- |
| `content` | 模型原始输出文本（可能含代码围栏），仅用于调试/展示原文 |
| `result.type` | `full` 表示解析出了 JSON（页面场景是 PageSchema，结构化场景是场景结果）；`raw` 解析失败，此时用 `result.content` 展示原文 |
| `result.schema` | **应用结果用这个**；页面场景是 PageSchema 对象，`mock_generate` 可能是数组；`type=raw` 时不存在 |
| `result.explanation` | 给用户看的修改说明；**始终是字符串**，模型没给时为 `""`（不是 `null`） |
| `result.warnings` | 字符串数组，非空时应提示用户。常见来源：模型直接返回 PageSchema（已自动包装）、结果超过 256KB、模型输出被截断、会话记录保存失败 |
| `result.parseOk` | 是否成功解析出 JSON |
| `result.validated` | 页面场景（`page_generate` / `page_modify` / `page_generate_from_plan`）为真实校验结果：结构与引用检查通过才是 `true`；结构化场景恒为 `false`。**`true` 不担保渲染正确或业务语义正确** |
| `result.validation` | 页面场景的校验明细：`{ validated, errors[], warnings[], catalogCoverage }`；结构化场景不存在。错误码与处理见 §7.6 |
| `result.repairRounds` | 本次自动修复轮数（0 或 1）；仅页面场景且出现可修复 errors 时可能为 1 |
| `result.schemaBytes` / `schemaHash` | 结果大小、结果哈希，可用于展示/去重 |
| `usage` | 本次 token 用量；`estimated=true` 表示上游未返回、按字符估算 |
| `truncated` | 结果可能不完整：上游 `finish_reason=length`，**或解析出的结果超过 256KB（`max-schema-bytes`）时为 `true`**；两种情况都不要自动应用 |
| `truncatedMessage` | 截断原因的中文提示，可直接展示；未截断时为 `null`。页面场景的 `max_tokens` 为 131072，达到上限时给出「AI 输出达到长度上限…」 |
| `finishReason` | `stop` / `length` 等，缺省为 `stop`（不会为 `null`）；**总超时不会走到 `done`**，而是发 `error`（`retryable=true`） |
| `model` | 请求的模型 |
| `upstreamModel` | 上游实际返回的模型，可能为 `null` |

`done` 的 `usage` 是 **JSON 数字**（不是字符串），可直接算术运算。

#### `error`

```json
{
  "code": 1200,
  "message": "AI 服务繁忙，请稍后重试",
  "retryable": true,
  "conversationId": "6adf1c240a584354bf39797c",
  "assistantMessageId": "6adf1c240a584354bf39797e",
  "partial": true
}
```

| 字段 | 说明 |
| --- | --- |
| `code` | 业务码（通常是 `1200`，内部异常为 `5000`） |
| `message` | 可直接展示给用户 |
| `retryable` | 是否建议重试（429/5xx/超时/连接失败为 `true`） |
| `partial` | 已收到并保存了部分内容；可展示「已生成部分内容」 |
| `conversationId` / `assistantMessageId` | 便于刷新历史或定位消息 |

常见文案：

- `AI 服务鉴权失败，请联系管理员`（上游 401/403，不可重试）
- `AI 服务额度不足，请联系管理员`（上游 402，不可重试）
- `AI 服务繁忙，请稍后重试`（上游 429，可重试）
- `AI 服务暂不可用，请稍后重试`（上游 5xx，可重试）
- `AI 服务无法处理本次请求，请调整内容后重试`（上游 400，不可重试）
- `AI 服务调用失败，请稍后重试`（上游其它状态码，不可重试）
- `AI 服务响应超时，请稍后重试`（可重试）
- `AI 服务连接失败，请稍后重试`（可重试）
- `AI 生成超时（超过 180 秒），请重试`（`code=1200`、`retryable=true`；**总超时按错误处理**，不会再发 `done`）
- `AI 输出达到长度上限（max_tokens=…），未能返回可用内容；请缩小需求范围后重试`（`code=1200`，可缩小需求后重试）
- `模型未返回内容，请稍后重试`（上游正常结束但正文为空）
- `AI 服务异常`（`code=5000`，不可重试，属服务端未预期错误）

> SSE 阶段的错误不会再变成 JSON；收到 `error` 后应按终止事件处理，不要继续等 `done`。

---

## 6. 前端流式解析示例

以下代码可直接作为 `utils/aiStream.ts` 的基础实现（框架无关）。

```ts
import type { R } from './types'

export type AiScene =
  | 'page_generate'
  | 'page_modify'
  | 'page_plan'
  | 'page_generate_from_plan'
  | 'page_repair'
  | 'api_generate'
  | 'structure_generate'
  | 'mock_generate'
  | 'contract_generate'
  | 'copy_generate'
  | 'action_generate'
  | 'variable_generate'
  | 'dict_generate'
  | 'page_diagnose'
  | 'style_generate'

export interface ChatStreamRequest {
  conversationId?: string
  scene: AiScene | string
  message: string
  pageId?: string
  /**
   * 页面场景：pageSchema 必填；
   * 结构化场景：按场景放自己的字段（apiDraftSchema / mockSchema / targets ...）。
   * 未知顶层字段会被后端保留并原样传给模型。
   */
  context: {
    pageSchema?: Record<string, unknown>
    selectedElementId?: string
    componentCatalog?: Array<{ type: string; name?: string }>
    schemaContract?: string
    locale?: string
    [key: string]: unknown
  }
}

export interface AiMeta {
  conversationId: string
  userMessageId: string
  assistantMessageId: string
  scene: string
  model: string
  promptVersion: string
  startedAt: string
  resultTrusted: false
}

export interface AiDoneResult {
  type: 'full' | 'raw'
  /** 页面场景：PageSchema 对象；结构化场景：场景结果对象；mock_generate 可能是数组 */
  schema?: Record<string, unknown> | unknown[]
  /** 始终是字符串；模型没给时为 "" */
  explanation: string
  warnings: string[]
  parseOk: boolean
  validated: false
  schemaBytes: number
  schemaHash?: string
  /** 仅 type=raw 时存在 */
  content?: string
}

export interface AiDone {
  conversationId: string
  messageId: string
  finishReason: string
  content: string
  result: AiDoneResult
  usage: {
    promptTokens: number
    completionTokens: number
    totalTokens: number
    estimated: boolean
  }
  durationMs: number
  truncated: boolean
  truncatedMessage: string | null
  reasoningChars: number
  model: string
  upstreamModel: string | null
}

export interface AiStreamError {
  code: number
  message: string
  retryable: boolean
  conversationId: string
  assistantMessageId: string
  partial: boolean
}

export class AiApiError extends Error {
  constructor(public code: number, message: string) {
    super(message)
    this.name = 'AiApiError'
  }
}

export interface AiStreamHandlers {
  onMeta?: (meta: AiMeta) => void
  onReasoning?: (text: string) => void
  onDelta?: (text: string) => void
  onPing?: () => void
  onDone?: (done: AiDone) => void
  onError?: (error: AiStreamError) => void
  /** 本地主动 abort 时触发；服务端会保存 cancelled，不会发 done/error */
  onAborted?: () => void
}

interface StreamOptions {
  baseURL: string
  accessToken: string
  signal?: AbortSignal
}

export async function streamAiChat(
  request: ChatStreamRequest,
  handlers: AiStreamHandlers,
  options: StreamOptions,
): Promise<void> {
  const res = await fetch(`${options.baseURL}/api/ai/chat/stream`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${options.accessToken}`,
    },
    body: JSON.stringify(request),
    signal: options.signal,
  })

  const contentType = res.headers.get('content-type') ?? ''

  // 流开始前失败：普通 JSON R
  if (!contentType.includes('text/event-stream')) {
    const body = (await res.json().catch(() => null)) as R<unknown> | null
    if (body && body.code !== 0) throw new AiApiError(body.code, body.message)
    throw new AiApiError(5000, 'AI 服务未返回事件流')
  }

  if (!res.body) throw new AiApiError(5000, '当前浏览器不支持流式响应')

  const reader = res.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let terminal = false

  try {
    while (!terminal) {
      const { value, done } = await reader.read()
      if (done) break

      buffer += decoder.decode(value, { stream: true })
      buffer = buffer.replace(/\r\n/g, '\n')

      let boundary: number
      while ((boundary = buffer.indexOf('\n\n')) >= 0) {
        const block = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        const parsed = parseSseBlock(block)
        if (!parsed) continue

        const data = safeJson(parsed.data)
        if (data === null) continue
        switch (parsed.event) {
          case 'meta':
            handlers.onMeta?.(data as AiMeta)
            break
          case 'reasoning':
            handlers.onReasoning?.((data as { content: string }).content)
            break
          case 'delta':
            handlers.onDelta?.((data as { content: string }).content)
            break
          case 'ping':
            handlers.onPing?.()
            break
          case 'done':
            terminal = true
            handlers.onDone?.(data as AiDone)
            break
          case 'error':
            terminal = true
            handlers.onError?.(data as AiStreamError)
            break
          default:
            // 忽略未知事件，保持向后兼容
            break
        }
      }
    }

    if (!terminal && !options.signal?.aborted) {
      throw new AiApiError(5000, 'AI 流意外中断，请重试')
    }
  } catch (error) {
    if (options.signal?.aborted) {
      handlers.onAborted?.()
      return
    }
    throw error
  } finally {
    try {
      reader.releaseLock()
    } catch {
      // ignore
    }
  }
}

function parseSseBlock(block: string): { event: string; data: string } | null {
  let event = 'message'
  const dataLines: string[] = []

  for (const line of block.split('\n')) {
    if (!line || line.startsWith(':')) continue
    if (line.startsWith('event:')) {
      event = line.slice(6).trim()
    } else if (line.startsWith('data:')) {
      dataLines.push(line.slice(5).replace(/^ /, ''))
    }
  }

  if (dataLines.length === 0) return null
  return { event, data: dataLines.join('\n') }
}

function safeJson(text: string): unknown {
  try {
    return JSON.parse(text)
  } catch {
    return null
  }
}
```

### 6.1 调用示例

```ts
import { ref } from 'vue'

const controller = new AbortController()
const reasoning = ref('')
const answer = ref('')
const conversationId = ref<string>()

await streamAiChat(
  {
    conversationId: conversationId.value,
    scene: 'page_generate',
    message: userInput.value,
    context: {
      pageSchema: editorStore.currentSchema, // 当前画布，不是上一次保存的版本
      locale: 'zh-CN',
    },
  },
  {
    onMeta(meta) {
      conversationId.value = meta.conversationId
      setAssistantMessageId(meta.assistantMessageId)
    },
    onReasoning(text) {
      reasoning.value += text
    },
    onDelta(text) {
      answer.value += text
    },
    onDone(done) {
      if (!done.result.parseOk || !done.result.schema) {
        showError('AI 未返回可用的页面结构', done.result.warnings)
        return
      }
      if (done.truncated) {
        // truncatedMessage 是后端给好的中文提示；为空时兜底
        showWarning(done.truncatedMessage || '生成结果可能不完整，请确认后再应用')
      }
      pendingSchema.value = done.result.schema
      showApplyConfirm(done.result.explanation, done.result.warnings)
    },
    onError(error) {
      showError(error.message, error.retryable ? '可重试' : undefined)
    },
    onAborted() {
      showToast('已停止生成')
    },
  },
  {
    baseURL: import.meta.env.VITE_BASE_URL,
    accessToken: authStore.accessToken,
    signal: controller.signal,
  },
)

// 用户点击“停止”
controller.abort()
```

结构化场景同理，只是 `context` 换成场景字段，`done.result.schema` 直接是结果对象：

```ts
await streamAiChat(
  {
    scene: 'copy_generate',
    message: '为页面标题和刷新按钮生成文案',
    context: {
      pageName: '设备总览',
      targets: [
        { targetId: 't1', elementId: 'el_title', path: 'props.text', field: 'text', current: '' },
      ],
    },
  },
  {
    onDone(done) {
      if (!done.result.parseOk) {
        showError('AI 未返回可解析的 JSON', done.result.warnings)
        return
      }
      // copy_generate 的结果形如 { items: [{ targetId, value }], explanation }
      const payload = done.result.schema as { items?: unknown[] }
      applyCopyItems(payload?.items ?? [])
    },
    onError(error) {
      showError(error.message, error.retryable ? '可重试' : undefined)
    },
  },
  { baseURL: import.meta.env.VITE_BASE_URL, accessToken: authStore.accessToken },
)
```

### 6.2 性能建议

- `delta` 默认已被后端限速（约 150 字符/秒），但大结果在延迟预算用完后会成块下发。
  仍建议用 `requestAnimationFrame` / 50ms 节流批量更新文本，不要每帧触发整页重渲染。
- `reasoning` 可能比正文还长，UI 应限制高度并折叠。
- **只解析一次 JSON**：在 `done` 里拿 `result.schema`，不要每帧 `JSON.parse(answer)`。

---

## 7. 结果校验与应用

> 页面场景后端会做「结构 + 引用」校验，结果在 `done.result.validation`；结构化场景的
> `done.result.validated` 恒为 `false`。即使 `validated=true`，也只表示结构/引用通过，
> **不担保渲染正确或业务语义正确**，前端仍应按 7.1–7.4 校验后再应用。

### 7.1 页面场景：应用前必须做的事

```ts
function applyAiSchema(current: PageSchema, result: AiDoneResult) {
  if (!result.parseOk || !result.schema) {
    throw new Error('AI 未返回可用的 PageSchema')
  }

  const schema = structuredClone(result.schema) as PageSchema

  // 1) 页面 ID 以当前页面为准，避免 AI 改写/丢失
  if (current.pageId) schema.pageId = current.pageId

  // 2) 结构校验（最低要求）
  validatePageSchema(schema)

  // 3) 交给编辑器 store 替换/合并
  //    推荐先展示 diff / 预览，用户确认后再替换
  editorStore.replaceSchema(schema)

  // 4) 保存仍走 free-page 的保存接口；不要直接写数据库
  // await savePageSchema(schema)
}
```

### 7.2 页面结构最低校验

后端不校验以下内容，前端至少要做：

```ts
function validatePageSchema(schema: PageSchema) {
  if (!schema || typeof schema !== 'object') throw new Error('schema 不是对象')
  if (!Array.isArray(schema.elements)) throw new Error('elements 必须是数组')
  if (!schema.elementsMap || typeof schema.elementsMap !== 'object') {
    throw new Error('elementsMap 必须是对象')
  }

  const map = schema.elementsMap as Record<string, any>
  const ids = new Set<string>()

  for (const [key, element] of Object.entries(map)) {
    if (!element || typeof element !== 'object') throw new Error(`元素 ${key} 不是对象`)
    const id = element.id ?? key
    if (typeof id !== 'string' || !id) throw new Error(`元素 ${key} 缺少合法 id`)
    if (ids.has(id)) throw new Error(`元素 id 重复：${id}`)
    ids.add(id)
  }

  // 父子引用存在 + 无环
  for (const [key, element] of Object.entries(map)) {
    const children = (element as any).children
    if (Array.isArray(children)) {
      for (const childId of children) {
        if (!map[childId]) throw new Error(`元素 ${key} 引用了不存在的子元素 ${childId}`)
      }
    }
  }
  assertNoCycle(map)

  // 根节点必须在 map 中
  for (const root of schema.elements as any[]) {
    const id = root?.id
    if (!id || !map[id]) throw new Error(`根元素 ${id ?? '(无 id)'} 不在 elementsMap 中`)
  }
}

function assertNoCycle(map: Record<string, any>) {
  const visiting = new Set<string>()
  const visited = new Set<string>()

  const visit = (id: string) => {
    if (visiting.has(id)) throw new Error(`元素树存在环：${id}`)
    if (visited.has(id)) return
    visiting.add(id)
    const node = map[id]
    if (node && Array.isArray(node.children)) {
      for (const childId of node.children) visit(String(childId))
    }
    visiting.delete(id)
    visited.add(id)
  }

  for (const id of Object.keys(map)) visit(id)
}
```

### 7.3 组件类型校验

如果请求里传了 `componentCatalog`，模型应只使用目录中的 `type`。前端可进一步校验：

```ts
function validateComponentTypes(
  schema: PageSchema,
  componentCatalog?: Array<{ type: string; name?: string }>,
) {
  const allowed = new Set((componentCatalog ?? []).map(item => item.type))
  if (allowed.size === 0) return

  for (const element of Object.values(schema.elementsMap as Record<string, any>)) {
    if (element.type && !allowed.has(element.type)) {
      // 不要直接崩溃：提示用户/选择忽略或让用户确认
      console.warn('AI 使用了目录之外的组件类型', element.type)
    }
  }
}
```

### 7.4 结构化场景校验

结构化场景的结果**不是** PageSchema，按 `scene` 分别校验。共同原则：

1. **ID 只能来自输入**：`issueId` / `targetId` / `elementId` / `apiId` / 变量名 / 字典名
   必须能在本次 `context` 中找到；找不到的条目直接丢弃（或标记“需确认”），不要猜。
2. **只合并、不重建**：`contract_generate`（契约补全）只把 `notes[].path` 命中现有字段树的值合并回去；
   路径必须逐字匹配（数组元素写作 `list[].field`），AI 不能新增字段。
3. **不兜底**：`action_generate` 若解析失败，或动作里的 `apiId` / 变量名对不上，前端应直接报错并让用户重试，
   不要用默认动作填充。
4. **词表约束**：`style_generate` 的 `tokens` key 必须属于样式集已有 Token 词表，只应用非默认值；
   颜色必须是 `#rrggbb`。
5. `mock_generate` 的结果是**数据本体**，可能是数组；不要期望 `{ items: ... }` 包装。
6. `api_generate` / `variable_generate` / `dict_generate` 在管理端（数据源 / 变量 / 字典）返回
   **单个对象**，不是页面侧的 `{ api }` / `{ variables }` / `{ dicts }` 包装；按入口区分校验。

各场景最低校验：

```ts
type SceneValidator = (result: unknown, context: Record<string, unknown>) => string[]

const validators: Record<string, SceneValidator> = {
  api_generate(result, ctx) {
    const r = result as any
    // 管理端数据源模式：单个对象（context 含 dataSourceSchema / currentDataSource 等）
    if (!r?.api && (r?.code || r?.sourceType || (ctx as any).dataSourceSchema)) {
      const errors: string[] = []
      if (!r?.code) errors.push('数据源缺少 code')
      if (!r?.name) errors.push('数据源缺少 name')
      if (!r?.sourceType) errors.push('数据源缺少 sourceType')
      if (r?.method && !['GET', 'POST'].includes(r.method)) errors.push('method 只允许 GET/POST')
      return errors
    }
    // 页面接口模式
    const errors: string[] = []
    if (!r?.api || typeof r.api !== 'object') errors.push('缺少 api')
    if (r?.api?.method && !['GET', 'POST'].includes(r.api.method)) errors.push('method 只允许 GET/POST')
    return errors
  },
  structure_generate(result) {
    const r = result as { columns?: unknown[]; grids?: unknown[] }
    return r?.columns || r?.grids ? [] : ['columns / grids 至少有一个']
  },
  mock_generate(result) {
    return Array.isArray(result) || (result && typeof result === 'object')
      ? []
      : ['Mock 结果必须是对象或数组']
  },
  contract_generate(result, ctx) {
    const notes = (result as { notes?: Array<{ path?: string; value?: unknown }> })?.notes ?? []
    const rawPaths = ((ctx as any).paths ?? []) as Array<string | { path: string }>
    const knownPaths = new Set(rawPaths.map(p => (typeof p === 'string' ? p : p.path)))
    return notes
      .filter(n => !n.path || (knownPaths.size > 0 && !knownPaths.has(n.path)))
      .map(n => `未命中的路径：${n.path}`)
  },
  copy_generate(result, ctx) {
    const targetIds = new Set(
      ((ctx as { targets?: Array<{ targetId: string }> }).targets ?? []).map(t => t.targetId),
    )
    const items = (result as { items?: Array<{ targetId?: string }> })?.items ?? []
    return items.filter(i => !i.targetId || !targetIds.has(i.targetId)).map(i => `未知 targetId：${i.targetId}`)
  },
  action_generate(result) {
    const r = result as { actions?: unknown[] }
    return Array.isArray(r?.actions) ? [] : ['缺少 actions 数组']
  },
  variable_generate(result, ctx) {
    const r = result as any
    // 管理端模块变量：单个对象，字段是 code / valueType
    if (!Array.isArray(r?.variables) && ((ctx as any).currentVariable || (ctx as any).modules)) {
      const errors: string[] = []
      if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(r?.code ?? '')) errors.push('code 不是合法标识符')
      if (!['string', 'number', 'boolean', 'object'].includes(r?.valueType)) errors.push('valueType 非法')
      if (r && 'value' in r && !valueTypeMatches(r.valueType, r.value)) errors.push('value 与 valueType 不匹配')
      return errors
    }
    return Array.isArray(r?.variables) ? [] : ['缺少 variables 数组']
  },
  dict_generate(result, ctx) {
    const r = result as any
    // 管理端数据字典：单个对象，字段是 dictType / dictTypeName
    if (!Array.isArray(r?.dicts) && ((ctx as any).currentDict || (ctx as any).modules)) {
      const errors: string[] = []
      if (!r?.dictType) errors.push('缺少 dictType')
      if (!r?.dictTypeName) errors.push('缺少 dictTypeName')
      const codes = (r?.items ?? []).map((i: any) => i?.code)
      if (new Set(codes).size !== codes.length) errors.push('items.code 重复')
      return errors
    }
    return Array.isArray(r?.dicts) ? [] : ['缺少 dicts 数组']
  },
  page_diagnose(result) {
    const r = result as { summary?: string; findings?: unknown[] }
    return r?.summary && Array.isArray(r?.findings) ? [] : ['缺少 summary / findings']
  },
  style_generate(result) {
    const r = result as { tokens?: Record<string, unknown> }
    return r?.tokens && typeof r.tokens === 'object' ? [] : ['缺少 tokens']
  },
}

function valueTypeMatches(type: string, value: unknown): boolean {
  switch (type) {
    case 'string':
      return typeof value === 'string'
    case 'number':
      return typeof value === 'number'
    case 'boolean':
      return typeof value === 'boolean'
    case 'object':
      return value !== null && typeof value === 'object'
    default:
      return false
  }
}
```

### 7.5 页面应用策略

- **推荐**：先展示「AI 修改预览 / diff」，用户点「应用」后再替换画布，最后走正常保存。
- 若直接替换：保留当前 `pageId`、页面级 `apis/variables/dicts` 等 AI 可能误改的字段（按产品策略）。
- `truncated=true` 或 `parseOk=false` 时**不要自动应用**。
- `truncated=true` 时必须有醒目提示（推荐直接展示 `done.truncatedMessage`），并禁用「一键应用」。
- `result.warnings` 非空时要在 UI 上展示。
- `result.validated=false` 且 `validation.errors` 非空时，展示错误列表并让用户确认后再应用；
  不要静默忽略，也不要因此重试生成（先让用户调整需求或手工修复）。
- 保存仍调用 free-page 的 `POST /api/pages/saveSchema`（或现有保存流程），AI 服务不写页面。

### 7.6 后端校验错误码（`done.result.validation`）

`validation = { validated, errors[], warnings[], catalogCoverage }`，每项
`{ code, path, elementId?, message }`。

| code | 级别 | 含义 | 前端处理 |
| --- | --- | --- | --- |
| `SCHEMA_SHAPE` | error | 缺 `elements` / `elementsMap`，或类型不对 | 不要应用；提示重新生成 |
| `ELEMENT_ID` | error | id 重复、缺 id、`elementsMap` 与树不一致 | 不要应用 |
| `UNKNOWN_COMPONENT` | error | 组件类型不在当前启用目录 | 不要应用；提示模型使用了不存在的组件 |
| `MISSING_RESOURCE` | error | 数据源 / 字典 / 变量 / 模块引用不存在 | 不要应用；提示绑定缺失 |
| `CHILD_TYPE` | warning | 父子组件类型不匹配 | 可应用但需提示 |
| `UNKNOWN_PROP` / `PROP_TYPE` | warning | props 未在契约中声明 / 类型不符 | 可应用但需提示；契约来自描述符派生，可能不全 |
| `CONTRACT_MISSING` | warning | 缺少组件契约，跳过 props 校验 | 可应用 |
| `RESOURCE_UNREACHABLE` | warning | free-page 或组件目录暂时不可达，跳过对应校验 | 可应用，但要提示「部分校验未完成」 |

`catalogCoverage` 为 `high / medium / low`，表示有 props 契约的组件占比，可用于提示校验强度。

---

## 8. 会话历史

### 8.1 会话列表

```http
POST {baseURL}/api/ai/conversations/list
```

请求体（可选，全部字段可省略）：

```json
{ "page": 1, "pageSize": 20, "scene": "page_generate", "pageId": "1001" }
```

响应：

```json
{
  "code": 0,
  "data": {
    "list": [
      {
        "id": "6adf1c240a584354bf39797c",
        "title": "生成一个设备总览页面",
        "scene": "page_generate",
        "pageId": "1001",
        "lastMessagePreview": "新增了 4 个指标卡和 1 个折线图",
        "messageCount": 4,
        "promptTokens": 3000,
        "completionTokens": 2500,
        "totalTokens": 5500,
        "createdAt": "2026-10-26T17:19:47.118",
        "updatedAt": "2026-10-26T17:20:12.715",
        "lastMessageAt": "2026-10-26T17:20:12.715"
      }
    ],
    "total": 1
  },
  "message": "成功"
}
```

- 只返回当前登录用户的会话，按 `lastMessageAt` 倒序。
- `pageSize` 最大 100，默认 20。
- 新建会话的标题自动取首条 `message` 压缩空白后的前 30 个字符（为空则为 `新会话`），之后可通过改名接口覆盖。

### 8.2 会话详情

```http
GET {baseURL}/api/ai/conversations/detail?id=<conversationId>
```

响应：

```json
{
  "code": 0,
  "data": {
    "conversation": { "...": "同列表项" },
    "messages": [
      {
        "id": "6adf...",
        "role": "user",
        "scene": "page_generate",
        "content": "生成一个设备总览页面",
        "explanation": null,
        "status": "final",
        "model": "deepseek-v4-pro",
        "upstreamModel": null,
        "promptVersion": "398d73685970",
        "finishReason": null,
        "promptTokens": 0,
        "completionTokens": 0,
        "totalTokens": 0,
        "usageEstimated": false,
        "schemaHash": null,
        "resultSchemaBytes": 0,
        "resultType": null,
        "truncated": false,
        "reasoningChars": 0,
        "errorCode": null,
        "errorMessage": null,
        "createdAt": "2026-10-26T17:19:47.118",
        "completedAt": null
      },
      {
        "id": "6adf...",
        "role": "assistant",
        "content": "{\"type\":\"full\",\"schema\":{...}}",
        "explanation": "新增了 4 个指标卡和 1 个折线图",
        "status": "final",
        "resultType": "full",
        "schemaHash": "0123456789abcdef",
        "totalTokens": 2834,
        "truncated": false,
        "reasoningChars": 4551,
        "createdAt": "2026-10-26T17:19:47.118",
        "completedAt": "2026-10-26T17:20:12.715"
      }
    ],
    "hasMore": false
  },
  "message": "成功"
}
```

要点：

- 只返回**最近 200 条**消息（时间正序）。`hasMore=true` 表示还有更早消息，
  **当前没有“加载更早消息”的接口**，前端只能提示“仅显示最近 200 条”。
- assistant 的 `content` 是模型原始输出；要还原 schema，需要自己解析：

```ts
function extractSchemaFromHistory(message: AiMessage): PageSchema | null {
  if (message.role !== 'assistant' || message.status !== 'final' || !message.content) return null
  try {
    const root = JSON.parse(message.content)
    if (root?.schema && typeof root.schema === 'object') return root.schema
    if (root?.elements || root?.elementsMap) return root
  } catch {
    // 非 JSON，忽略
  }
  return null
}
```

- `status`：`final` / `failed` / `cancelled`。
- `resultType`：`full` / `raw`，失败的 assistant 可能为 `null`。
- 历史 assistant 不返回 `result` 对象，只有 `content` / `explanation` / `schemaHash`。
- **时间字段**（`createdAt` / `updatedAt` / `lastMessageAt` / `completedAt`）是服务器本地时间，
  不带时区（形如 `2026-10-26T17:20:12.715`）；SSE 的 `startedAt` 才是带 `Z` 的 UTC。
  跨时区展示时要注意，不要直接当 UTC 解析。

### 8.3 改名 / 删除

```http
POST {baseURL}/api/ai/conversations/rename
{ "id": "6adf...", "title": "设备总览页生成" }
```

```http
POST {baseURL}/api/ai/conversations/delete
{ "id": "6adf..." }
```

- 标题不能为空，最长 100 字符（超长返回 `1001`）；服务端会去掉首尾空白。
- 删除是软删；消息保留但不再可访问（详情返回 `1100`）。
- 两个接口成功时 `data` 为 `null`，只判断 `code === 0`。

---

## 9. 错误处理与重试

### 9.1 两个阶段

| 阶段 | 表现 | 处理 |
| --- | --- | --- |
| 发出 `meta` 之前 | `Content-Type: application/json`，body 是 `R` | 按 `code` 处理；校验/配额类错误发生在保存用户消息之前，可直接重试 |
| 发出 `meta` 之后 | SSE `error` 事件 | 展示 `message`；用户消息已保存，重试会产生一条新的用户消息 |

### 9.2 错误分类

| `code` | 场景 | 前端动作 |
| --- | --- | --- |
| `1001` | 参数/上下文超限、scene 未注册 | 提示 `message`，修正输入 |
| `1002` | 未认证/token 过期 | 刷新 token 后重试一次；失败则登出 |
| `1100` | 会话不存在/非本人 | 清空当前 `conversationId`，按新会话重试 |
| `1200` | AI 未启用/未配置密钥/配额/单流锁/场景不一致/上游繁忙 | 展示 `message`；`retryable` 为 true 时可重试 |
| `5000` | 服务端内部异常 | 提示稍后重试 |

流开始前的 `1200` 是**业务限制**，不是偶发故障，具体文案见 §4.1；不要自动无限重试，
按提示让用户等待（单流锁/额度）或联系管理员（未启用/未配置密钥）。

> 1002 的刷新逻辑：AI 接口没有 `/api/auth/exchange` 那种双语义，直接按“token 过期”处理即可。

### 9.3 重试注意

- **流开始前失败**：校验/配额错误在保存用户消息之前发生，可以直接用同一请求体重试。
- **流开始后失败**（收到 `meta` 或部分 `delta` 后）：
  - 用户消息已经写入 Mongo；
  - 用同样的 `message` 重试，会在历史里多出一条用户消息；
  - 建议 UI 上把「重试」实现为：沿用 `conversationId`，提示用户“将重新发送同一指令”，
    或在重试时让用户编辑指令再发送。
- 后端没有幂等键/请求去重，前端不要自动无限重连。
- `partial=true` 时可将已收到的内容展示为“已生成部分”，并提供“重新生成”而不是“继续”。

### 9.4 停止生成

```ts
controller.abort()
```

- 服务端会：停止上游、保存 `cancelled` + 已收到的部分内容、释放配额锁。
- 前端不会收到 `done` / `error`；本地按“已停止”处理。
- 停止后 `conversationId` 仍然有效，可刷新历史或继续提问。
- 不要因为 `AbortError` 弹“请求失败”。

---

## 10. 状态机与 UI 建议

```text
idle
  └─(用户发送)─→ preparing
                   ├─(JSON 错误)─→ failed（保留输入，可重试）
                   └─(meta)──────→ streaming
                                     ├─(delta)─→ streaming（累积正文）
                                     ├─(error)─→ failed（保留 partial）
                                     ├─(done)──→ completed
                                     └─(abort)─→ cancelled
```

建议：

1. **流式期间禁用发送按钮**：后端单用户只允许一条流，前端应避免自造 `1200`。
2. **把 `meta` 的 `assistantMessageId` 作为气泡 id**，完成后用历史接口刷新也不会重复。
3. `reasoning` 折叠展示，默认不展开；不要混入正文。
4. `done.result.warnings` 用 warning 样式逐条展示。
5. `truncated=true` 时禁止“一键应用”，并展示 `done.truncatedMessage`（后端已给出可读原因），让用户确认或缩小需求重试。
6. `parseOk=false` 时展示 `result.content` 原文（`type=raw`）或直接提示重试。
7. 显示 token 用量/耗时可选，数据来自 `done.usage` / `done.durationMs`。
8. 会话列表按 `lastMessageAt` 倒序；新建会话后把 `meta.conversationId` 插入列表或重新拉取。
9. `page_modify` 时在输入框上展示“将修改选中元素：xxx”，避免用户误解。
10. 切换页面时：要么新建会话，要么继续同一会话并传新的 `pageId`（后端会更新会话的 pageId）。

---

## 11. curl 联调示例

> 先把 `TOKEN` 换成登录返回的 accessToken。

### 11.1 登录

```bash
curl -s -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}'
```

### 11.2 探测

```bash
curl -s http://localhost:8080/api/ai/config \
  -H "Authorization: Bearer $TOKEN"
```

### 11.3 页面生成（SSE）

```bash
curl -N -X POST http://localhost:8080/api/ai/chat/stream \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d '{
    "scene": "page_generate",
    "message": "生成一个只有标题的页面",
    "context": {
      "pageSchema": {
        "pageId": "1",
        "pageName": "测试",
        "config": {},
        "events": [],
        "apis": {},
        "variables": [],
        "elements": [],
        "elementsMap": {},
        "dicts": {},
        "version": 1
      },
      "locale": "zh-CN"
    }
  }'
```

### 11.4 页面修改（选中元素）

```bash
curl -N -X POST http://localhost:8080/api/ai/chat/stream \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d '{
    "conversationId": "<上一步 meta.conversationId>",
    "scene": "page_modify",
    "pageId": "1",
    "message": "把标题改成 Hello World",
    "context": {
      "pageSchema": { "...": "当前完整页面" },
      "selectedElementId": "el_heading_1",
      "locale": "zh-CN"
    }
  }'
```

### 11.5 结构化场景（示例：Mock 数据）

```bash
curl -N -X POST http://localhost:8080/api/ai/chat/stream \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d '{
    "scene": "mock_generate",
    "message": "生成 3 条设备数据，字段包含 id、name、status",
    "context": {
      "responseContract": [
        { "path": "id", "type": "string" },
        { "path": "name", "type": "string" },
        { "path": "status", "type": "string" }
      ]
    }
  }'
```

期望 `done.result.schema` 是**数组**，例如：

```json
[{ "id": "dev_001", "name": "空压机 A", "status": "running" }]
```

### 11.6 会话列表 / 详情

```bash
curl -s -X POST http://localhost:8080/api/ai/conversations/list \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d '{"page":1,"pageSize":20}'

curl -s "http://localhost:8080/api/ai/conversations/detail?id=<conversationId>" \
  -H "Authorization: Bearer $TOKEN"
```

> Swagger / Knife4j 对 SSE 的展示不完整（会等整条流结束或只显示为字符串），
> 联调流式请用 curl 或前端 fetch。

---

## 12. 常见坑

| # | 坑 | 正确做法 |
| --- | --- | --- |
| 1 | 用 `EventSource` 调接口 | 用 `fetch` + `ReadableStream`，才能 POST + Bearer |
| 2 | 只看 HTTP 状态码 | HTTP 恒 200；看 body 的 `code` / SSE 的 `error.code` |
| 3 | 不检查 `Content-Type` 就 `res.json()` | 先判断 `text/event-stream`，否则按 `R` 解析 |
| 4 | 每帧 `JSON.parse(delta 拼接)` | 只在 `done` 解析 `result.schema` |
| 5 | 把 `done.content` 当页面 | 用 `done.result.schema`（`type=raw` 时没有） |
| 6 | 不校验就替换画布 | 至少校验 `elements` / `elementsMap` / id 唯一 / 父子引用 / 无环 |
| 7 | 用 `truncated=true` 的结果直接保存 | 提示不完整，让用户确认或重试 |
| 8 | 重试时重复插入用户气泡 | 后端会再存一条用户消息；UI 需去重或提示 |
| 9 | 把 `conversationId` 丢了 | 收到 `meta` 立刻保存，后续请求带上 |
| 10 | 切换页面后继续用旧会话但不传新 `pageId` | 传新的 `pageId` 或新建会话 |
| 11 | 流式期间允许再次发送 | 后端单用户单流，第二条会 `1200`；前端禁用按钮 |
| 12 | 设置很短的客户端超时 | 后端流最长 180s；不要低于这个值 |
| 13 | 外部 Nginx 开启缓冲/压缩 | 需要 `proxy_buffering off`，否则会一次性收到整包 |
| 14 | 把 `1002` 当业务错误展示 | 触发 token 刷新并重试一次 |
| 15 | 把历史时间当 UTC | 会话接口时间是服务器本地时间，无时区 |
| 16 | 以为所有场景都要传 `pageSchema` | 只有 `page_generate` / `page_modify` 需要；结构化场景传各自字段 |
| 17 | 把 `result.schema` 一律当 PageSchema | 按 `scene` 归一；`mock_generate` 可能是数组 |
| 18 | 等总超时后的 `done.truncated` | 总超时（180s）发的是 `error` + `retryable=true`，不会再有 `done` |
| 19 | 对结构化结果里的未知 id 直接套用 | id 必须回查输入；`contract_generate` 只合并命中路径 |
| 20 | 把 `pageId`/`conversationId` 用 `parseInt` | 都是字符串；雪花 id 超过 JS 安全整数 |
| 21 | 在 `pageSchema` / `message` 里放密钥 | 内容会发送到模型；禁止放敏感信息 |
| 22 | 把 AI 返回的 props 直接 `v-html` | AI 输出不可信；渲染前按组件规则转义/白名单 |

---

## 13. TypeScript 类型参考

```ts
export interface R<T> {
  code: number
  data: T
  message: string
}

export interface PageSchema {
  pageId?: string
  pageName?: string
  config?: Record<string, unknown>
  events?: unknown[]
  apis?: Record<string, unknown>
  variables?: unknown[]
  elements: unknown[]
  elementsMap: Record<string, unknown>
  dicts?: Record<string, unknown>
  version?: number
  [key: string]: unknown
}

export interface PageResult<T> {
  list: T[]
  total: number
}

export interface AiConfigScene {
  /** 见第 6 节的 AiScene；后端已注册的 15 个场景都会返回 */
  code: AiScene | string
  name: string
  model: string
  jsonMode: boolean
  maxTokens: number
}

export interface AiConfig {
  enabled: boolean
  reason: string | null
  provider: string
  defaultModel: string
  models: string[]
  scenes: AiConfigScene[]
  stream: {
    heartbeatSeconds: number
    timeoutSeconds: number
    throttleEnabled: boolean
    chunkChars: number
    intervalMs: number
    maxExtraDelayMs: number
  }
  limits: {
    maxInputChars: number
    maxContextBytes: number
    dailyRequests: number
    dailyTokens: number
  }
}

export interface Conversation {
  id: string
  title: string
  scene: string
  pageId: string | null
  lastMessagePreview: string
  messageCount: number
  promptTokens: number
  completionTokens: number
  totalTokens: number
  createdAt: string
  updatedAt: string
  lastMessageAt: string
}

export interface AiMessage {
  id: string
  role: 'user' | 'assistant'
  scene: string
  content: string
  explanation: string | null
  status: 'final' | 'failed' | 'cancelled'
  model: string | null
  upstreamModel: string | null
  promptVersion: string | null
  finishReason: string | null
  promptTokens: number
  completionTokens: number
  totalTokens: number
  usageEstimated: boolean
  schemaHash: string | null
  resultSchemaBytes: number
  resultType: 'full' | 'raw' | null
  truncated: boolean
  reasoningChars: number
  errorCode: number | null
  errorMessage: string | null
  createdAt: string
  completedAt: string | null
}

export interface ConversationDetail {
  conversation: Conversation
  messages: AiMessage[]
  hasMore: boolean
}

export interface PagePlan {
  summary: string
  confidence: 'high' | 'medium' | 'low'
  sections: Array<{
    title: string
    points?: string[]
    componentTypes?: string[]
    dataBindings?: Array<{ dataSourceCode?: string; dictType?: string; variableCode?: string }>
    citations?: string[]
    [key: string]: unknown
  }>
  risks: unknown[]
  openQuestions: unknown[]
  citations: Array<string | { chunkId: string }>
  [key: string]: unknown
}

export interface PagePlanVO {
  planId: string
  conversationId: string | null
  summary: string | null
  sections: PagePlan['sections']
  citations: PagePlan['citations']
  risks: unknown[]
  openQuestions: unknown[]
  confidence: 'high' | 'medium' | 'low' | null
  plan: PagePlan
  warnings: string[]
  mode: 'keyword' | 'hybrid'
  vectorUsed: boolean
  fallback: boolean
}

export interface ValidationIssue {
  code:
    | 'SCHEMA_SHAPE'
    | 'ELEMENT_ID'
    | 'UNKNOWN_COMPONENT'
    | 'CHILD_TYPE'
    | 'MISSING_RESOURCE'
    | 'UNKNOWN_PROP'
    | 'PROP_TYPE'
    | 'CONTRACT_MISSING'
    | 'RESOURCE_UNREACHABLE'
  path: string
  elementId?: string
  message: string
}

export interface ValidationResult {
  validated: boolean
  errors: ValidationIssue[]
  warnings: ValidationIssue[]
  catalogCoverage: 'high' | 'medium' | 'low'
}
```

---

## 附：后端接口一览

| 方法 | 路径 | 返回 |
| --- | --- | --- |
| `GET` | `/api/ai/config` | `R<AiConfig>` |
| `POST` | `/api/ai/chat/stream` | `text/event-stream`（流前错误为 `R`） |
| `POST` | `/api/ai/page/plan` | `R<PagePlanVO>`（同步） |
| `POST` | `/api/ai/page/plan/confirm` | `R<{planId,status}>` |
| `POST` | `/api/ai/page/plan/reject` | `R<{planId,status}>` |
| `POST` | `/api/ai/page/generate` | `text/event-stream`（流前错误为 `R`） |
| `POST` | `/api/ai/conversations/list` | `R<PageResult<Conversation>>` |
| `GET` | `/api/ai/conversations/detail?id=` | `R<ConversationDetail>` |
| `POST` | `/api/ai/conversations/rename` | `R<null>` |
| `POST` | `/api/ai/conversations/delete` | `R<null>` |

完整的机器可读契约见 `docs/openapi/free-code-api.json`（分组：`AI 助手` / `AI 会话` / `AI 页面规划`）。
