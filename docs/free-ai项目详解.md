# free-ai 项目详解

> 面向新加入同学的 **free-ai 全景说明**：它是什么、请求怎么走、代码怎么分层、数据存在哪、怎么配置和部署、有哪些坑。
>
> 实现细节以**代码**为准；架构决策与协议演进见《AI大模型服务设计文档.md》，前端接入见《AI前端对接文档.md》。
>
> 最后更新：2026-11-06

---

## 目录

1. [它是什么、边界在哪](#1-它是什么边界在哪)
2. [整体架构与请求链路](#2-整体架构与请求链路)
3. [代码结构](#3-代码结构)
4. [15 个场景与 Prompt 装配](#4-15-个场景与-prompt-装配)
5. [一次流式请求的完整生命周期](#5-一次流式请求的完整生命周期)
6. [SSE 事件协议](#6-sse-事件协议)
7. [输出节奏：DeltaPacer](#7-输出节奏deltapacer)
8. [结果解析](#8-结果解析)
9. [数据模型（MongoDB）](#9-数据模型mongodb)
10. [配额与并发](#10-配额与并发)
11. [配置体系](#11-配置体系)
12. [上游调用](#12-上游调用)
13. [安全边界](#13-安全边界)
14. [测试、构建与本地运行](#14-测试构建与本地运行)
15. [当前限制与已知坑](#15-当前限制与已知坑)
16. [相关文档](#16-相关文档)

---

## 1. 它是什么、边界在哪

`free-ai` 是低代码页面搭建平台的 **AI 服务**（默认端口 8083），只负责「编辑器里的 AI 能力」：

- **页面场景**：`page_generate`（生成整页）、`page_modify`（修改当前页/选中元素）
- **结构化场景**（10 个）：接口/数据源、组件结构、Mock、契约补全、文案、事件动作、变量、字典、页面诊断、样式集

它**不是**通用聊天服务，也**不碰业务数据**：

- 不读写 MySQL；只读调用 free-knowledge（组件目录、知识检索）与 free-page（资源清单校验），
  任一不可用只降级为 warning，不阻塞生成；
- 页面 Schema 由前端随请求上传，free-ai 把它当作**不透明 JSON**（Plan 草稿落 Mongo）；
- AI 返回的 Schema 只是**候选结果**，保存仍走 free-page；
- 页面场景会做结构 + 引用校验（`done.result.validation`），`validated=true` 也不担保渲染与业务语义；
  结构化场景不做业务校验。

技术栈：

| 项 | 值 |
| --- | --- |
| 语言 | Java 17 |
| 框架 | Spring Boot 3.2.6（Servlet MVC + `SseEmitter`） |
| 上游客户端 | Spring WebFlux `WebClient`（服务本身仍是 Servlet） |
| 文档库 | MongoDB（库 `free_ai`） |
| 缓存 | Redis（日配额、单用户流锁） |
| 注册/配置 | Nacos |
| 接口文档 | Knife4j / OpenAPI3 |

---

## 2. 整体架构与请求链路

```
浏览器
  │  fetch + ReadableStream
  │  （EventSource 不能 POST、不能带 Authorization）
  ▼
free-gateway:8080
  │  AuthGlobalFilter：校验 JWT → 剥离入站 X-* → 注入 X-User-Id / X-Username
  │  RouteConfig：/api/ai/** → lb://free-ai，路由级 response-timeout 240s
  ▼
free-ai:8083（Servlet MVC）
  ├─ UserContextInterceptor 读 X-* → UserContext(ThreadLocal)
  ├─ AiChatService：校验 → 配额 → 会话 → 历史 → prompt → 上游
  ├─ WebClient → http://192.168.9.188:13000/v1/chat/completions（流式）
  ├─ DeltaPacer → SseEventWriter → SseEmitter
  ├─ MongoDB free_ai：ai_conversations / ai_messages
  └─ Redis：日配额 + 单用户单流锁
```

关键点：

- **鉴权只发生在网关**。业务服务完全信任 `X-User-Id` 等请求头，因此 compose 里 free-ai 只有 `expose`、**没有 `ports`**，不能直接暴露到宿主机。
- `/api/ai/**` **不在网关白名单**，必须携带有效 JWT。
- 网关只对 AI 路由放宽响应超时（240s），并透传 SSE，不做响应缓冲。

---

## 3. 代码结构

```
com.free.ai
├── AiApplication                 @EnableDiscoveryClient + @ConfigurationPropertiesScan
├── controller/
│   ├── AiChatController          GET /api/ai/config、POST /api/ai/chat/stream
│   └── AiConversationController  会话 list/detail/rename/delete
├── service/
│   ├── AiChatService             流式主流程（本服务核心）
│   ├── ConversationService       Mongo 会话/消息读写与统计
│   ├── QuotaService              Redis Lua：日配额 + 单用户流锁
│   ├── ResultParser              模型输出解析（信封 / 裸对象 / raw 兜底）
│   ├── SseEventWriter            SSE 串行写、complete 幂等
│   └── DeltaPacer                delta 匀速切片（打字机效果）
├── client/
│   ├── ChatProvider              上游接口
│   ├── HttpChatProvider      WebClient 流式请求
│   ├── ChatChunkParser       reasoning_content / usage / [DONE]
│   ├── UpstreamErrorMapper       上游错误 → 用户友好文案
│   └── ChatRequest / ChatChunk / ChatMessage / UpstreamException
├── scene/
│   ├── AiSceneHandler            场景接口：code/prompt/buildMessages/parse
│   ├── BasePageScene             页面场景基类（要求 pageSchema）
│   ├── PageGenerateScene
│   ├── PageModifyScene
│   ├── BaseStructuredScene       结构化场景基类（不要求 pageSchema）
│   ├── StructuredScene
│   ├── StructuredSceneConfig     注册 10 个结构化场景 Bean
│   └── SceneRegistry             启动时校验 code/配置/prompt/模型
├── prompt/
│   ├── PromptService             classpath prompt 加载与缓存（不热更新）
│   └── HistoryBuilder            历史上下文窗口
├── model/document/               AiConversationDoc / AiMessageDoc
├── model/dto/                    ChatStreamDTO / ChatContextDTO / ...
├── model/vo/                     AiConfigVO / ConversationVO / ...
├── repository/                   Mongo Repository
├── config/                       AiProperties / WebClientConfig / AsyncConfig / Mongo 索引
└── support/                      AiJson（专用 ObjectMapper）/ HashUtils
```

Prompt 资源：

```
free-ai/src/main/resources/prompts/
├── manifest.yml
├── common/
│   ├── output-envelope.md        页面场景输出协议
│   ├── page-schema-guide.md      PageSchema 结构参考
│   └── structured-output.md      结构化场景输出协议
├── page-generate/system.md
├── page-modify/system.md
└── scenes/
    ├── api-generate/system.md
    ├── structure-generate/system.md
    ├── mock-generate/system.md
    ├── contract-generate/system.md
    ├── copy-generate/system.md
    ├── action-generate/system.md
    ├── variable-generate/system.md
    ├── dict-generate/system.md
    ├── page-diagnose/system.md
    └── style-generate/system.md
```

---

## 4. 15 个场景与 Prompt 装配

### 4.1 场景注册

`SceneRegistry` 在启动时校验四件事，任一不满足都会**启动失败**：

1. 场景 `code` 不重复；
2. `ai.scenes.<code>` 配置存在；
3. prompt 文件存在；
4. 场景模型在 `ai.models.allowed` 白名单内。

因此：**修改 `docs/nacos/free-ai.yml` 后必须重新导入 Nacos**，否则线上启动会失败。

### 4.2 页面场景（2 个）

继承 `BasePageScene`：

- 系统提示 = 场景 prompt + `common/output-envelope.md` + `common/page-schema-guide.md`
- 用户消息 = 上下文 JSON（`pageSchema` / `selectedElementId` / `componentCatalog` / `schemaContract`）+ 用户指令
- 强制要求 `context.pageSchema` 是 JSON 对象
- 输出契约：

```json
{
  "type": "full",
  "schema": { "...": "完整 PageSchema" },
  "explanation": "做了什么修改",
  "warnings": []
}
```

`page_modify` 会额外强调：有 `selectedElementId` 时优先只改该子树；没有时按整页指令修改，但保留无关部分。

### 4.2.1 先规划后生成（3 个，P1）

- `page_plan`：同步调用（`POST /api/ai/page/plan`），产出 `{summary,sections,risks,openQuestions,citations,confidence}`
  结构化 Plan；不要求 `pageSchema`，检索到的引用会按真实 chunkId 校正。
- `page_generate_from_plan`：`POST /api/ai/page/generate` 的 SSE 场景，按已确认 Plan 生成整页。
- `page_repair`：校验失败后的自动修复场景，仅后端调用（最多 1 轮）。
  Plan 草稿落 `free_ai.ai_page_drafts`，状态 `draft/confirmed/rejected/superseded`。

### 4.3 结构化场景（10 个）

继承 `BaseStructuredScene`：

- 系统提示 = 场景 prompt + `common/structured-output.md`
- 不要求 `pageSchema`
- 结果直接放在 `done.result.schema`
- `mock_generate` 允许返回数组，其余要求对象

`StructuredSceneConfig` 里每个场景就是一个 Bean。新增场景 = 加一个 Bean + 一个 prompt + 一段 `ai.scenes.*` 配置，Controller 完全不用动。

### 4.4 一码双用：页面侧 + 管理端

`api_generate` / `variable_generate` / `dict_generate` 同时服务页面侧和管理端，靠 context 特征分流：

| 场景 | 管理端模式触发条件 | 管理端输出 |
| --- | --- | --- |
| `api_generate` | `dataSourceSchema` / `currentDataSource` / `existingDataSources` / `sourceTypes` | 单个数据源对象 |
| `variable_generate` | `currentVariable` / `modules` | 单个模块变量对象 |
| `dict_generate` | `currentDict` / `modules` | 单个字典对象（字段是 `remark`，不是 `description`） |

`ChatContextDTO` 用 `@JsonAnySetter` 把未知字段原样保留到 `extra`，因此新增结构化场景通常不用改 DTO。

### 4.5 历史窗口

`HistoryBuilder` 只取最近 8 条 / 12000 字符，单条最多 4000 字符：

- 只保留 `status=final` 的 user / assistant 消息；
- assistant 优先取 `explanation`；
- 如果 assistant content 以 `{` / `[` 开头（说明是整份 Schema），直接丢弃——当前 Schema 已在 context 中，回放只会撑爆上下文。

---

## 5. 一次流式请求的完整生命周期

`AiChatService.stream()` 是核心，顺序如下。

### 5.1 流开始前（仍返回普通 JSON `R`）

1. `ensureConfigured()`：`ai.enabled` 为真且密钥非空；
2. 场景查找（`SceneRegistry.get`）；
3. `validateContext()`：
   - 页面场景必须有 `pageSchema`；
   - `message` ≤ 60000 字符；
   - context 序列化后 ≤ 128KB；
4. 会话归属与 scene 一致性校验（放在配额之前，避免非法请求占额度）；
5. 全局 `Semaphore`（默认 50 并发/实例）；
6. Redis Lua 原子获取「单用户流锁 + 日配额」；
7. 创建/复用会话、保存 user 消息、拼历史与 messages；
8. 创建 `SseEmitter`（180s），注册 `onCompletion / onError / onTimeout`。

### 5.2 流开始后

```text
meta（会话 id、消息 id、scene、model、promptVersion、startedAt、resultTrusted=false）
  → 启动心跳（默认 15s 一次 ping）
  → WebClient 订阅：
       timeout(idle 60s) → doOnComplete → take(180s) → publishOn(boundedElastic)
       每个 chunk：
         reasoning_content → reasoning 事件（原速）
         content           → DeltaPacer → delta 事件（默认 3 字/20ms）
         finish_reason / usage / upstreamModel 记录
  → 终态（CAS 保证只执行一次）：
       finalizeSuccess   → 保存 assistant(final) → done → complete → 释放锁/信号量
       finalizeError     → 保存 assistant(failed) → error → complete → 释放
       总超时            → failed + error(code=1200, retryable=true)，不发 done
       客户端断开/取消   → cancelled + partial content，不发 done/error
```

几个容易踩的细节：

- `UserContext` 是 ThreadLocal，**必须在 Controller 线程先取出 userId**，Reactor 回调里不能再读；
- Mongo 写放在 `boundedElastic`，不在 Netty event loop 上阻塞；
- `SseEventWriter` 对 `emitter.send` 加锁，因为上游回调与心跳线程可能并发；
- `complete()` 幂等，配合 CAS 避免重复落库、重复释放。

---

## 6. SSE 事件协议

### 6.1 接口

```
POST /api/ai/chat/stream
Content-Type: application/json
```

请求体（`ChatStreamDTO`）：

```json
{
  "conversationId": "可选；不传则新建会话",
  "scene": "page_generate",
  "message": "生成一个设备总览页面",
  "pageId": "可选；缺省取 context.pageSchema.pageId",
  "context": {
    "pageSchema": { "...": "可选，页面场景必填" },
    "selectedElementId": "可选，page_modify 优先只改该子树",
    "componentCatalog": [],
    "schemaContract": "可选",
    "locale": "zh-CN"
  }
}
```

成功时返回 `text/event-stream`（**不是** `R`）；流开始前的校验/配额/未配置错误仍是普通 JSON `R`。

### 6.2 事件

| 事件 | data | 说明 |
| --- | --- | --- |
| `meta` | `{conversationId,userMessageId,assistantMessageId,scene,model,promptVersion,startedAt,resultTrusted:false}` | 第一个事件 |
| `reasoning` | `{content}` | 上游思考增量，建议折叠 |
| `delta` | `{content}` | 最终正文增量 |
| `ping` | `{}` | 默认 15s，保活 |
| `done` | 见下 | 正常结束 |
| `error` | `{code,message,retryable,conversationId,assistantMessageId,partial}` | 失败/超时 |

`done`：

```json
{
  "conversationId": "...",
  "messageId": "...",
  "finishReason": "stop",
  "content": "模型原始输出",
  "result": {
    "type": "full",
    "schema": {},
    "explanation": "说明",
    "warnings": [],
    "parseOk": true,
    "validated": true,
    "validation": { "validated": true, "errors": [], "warnings": [], "catalogCoverage": 1.0 },
    "repairRounds": 0,
    "schemaBytes": 12345,
    "schemaHash": "ab12cd34ef56..."
  },
  "usage": { "promptTokens": 0, "completionTokens": 0, "totalTokens": 0, "estimated": false },
  "durationMs": 1234,
  "truncated": false,
  "reasoningChars": 0,
  "model": "deepseek-flash",
  "upstreamModel": "deepseek-flash"
}
```

语义边界：

- **总超时**（180s）发 `error` + `retryable=true`，**不发 `done`**；
- `truncated=true` 只对应上游 `finish_reason=length`；
- 解析失败不中断请求：`type=raw`、`parseOk=false`，前端可展示原文或提示重试；
- `validated` / `validation`：页面场景会做结构与引用校验（`SCHEMA_SHAPE` / `ELEMENT_ID` /
  `UNKNOWN_COMPONENT` / `MISSING_RESOURCE` 等），`validated=true` 只表示结构 + 引用通过，
  不担保渲染正确或业务语义；结构化场景不做业务校验。`repairRounds` 记录自动修复轮次。

### 6.3 前端使用方式

- 必须用 `fetch` + `ReadableStream`（或 `@microsoft/fetch-event-source`）；
- 根据响应 `Content-Type` 分流：`application/json` 按 `R` 处理，`text/event-stream` 按事件流处理；
- 不要在每帧 `JSON.parse`，先累积文本，最终以 `done.result` 为准；
- 超过约 45s 没收到任何事件（含 `ping`）可主动 abort。

---

## 7. 输出节奏：DeltaPacer

上游 token 往往成批到达，直接转发前端会「瞬间刷满」。`DeltaPacer` 把正文重新切片后匀速发送：

```yaml
ai:
  stream:
    throttle-enabled: true   # 关闭则恢复逐 chunk 直发
    chunk-chars: 3           # 每帧最多 3 个字符
    interval: 20ms           # 约 150 字符/秒
    max-extra-delay: 15s     # 单流累计额外延迟上限
    max-buffer-chars: 4096   # 待发送积压上限
```

行为：

- 只限速 `delta`，`reasoning` 保持原速；
- 上游本身比目标速率慢时不会额外等待；
- 累计额外延迟超过 `max-extra-delay` 或积压超过 `max-buffer-chars` 时**一次性下发剩余内容**，避免拖到 180s 总超时；
- 参数通过 `GET /api/ai/config` 的 `stream` 字段暴露，前端可据 `throttleEnabled` 决定是否再做本地动画。

**取舍**：大结果（整页 PageSchema）后半段仍可能成块到达。想要全程平滑需要放大 `max-extra-delay`，但这会直接拉长请求总时长。

---

## 8. 结果解析

`ResultParser` 有两套入口。

### 8.1 页面场景 `parse()`

接受：

- 标准信封 `{type:"full", schema:{...}}`；
- 裸 PageSchema（含 `elements` / `elementsMap` 时自动包装）；
- 带 Markdown 代码围栏或前后说明文字（取第一个 `{` 到最后一个 `}`）；
- `schema` 被二次编码成字符串时自动再解析。

### 8.2 结构化场景 `parseStructured()`

- 接受对象或数组；
- **只在明显的信封**（`type=full/raw`，或小对象且无业务字段）才解包 `schema`，避免把 Mock 数据里恰好叫 `schema` 的字段误当信封。

解析失败一律返回 `raw` 兜底，不抛异常。

---

## 9. 数据模型（MongoDB）

库：`free_ai`，三个集合。

### 9.1 `ai_conversations`

```text
_id, userId, title, scene, pageId, lastMessagePreview,
messageCount, promptTokens, completionTokens, totalTokens,
deleted(0/1), deletedAt, createdAt, updatedAt, lastMessageAt
```

### 9.2 `ai_messages`

```text
_id, conversationId, userId, role, scene,
content, explanation,
status(streaming/final/failed/cancelled),
model, upstreamModel, promptVersion, finishReason,
promptTokens, completionTokens, totalTokens, usageEstimated,
schemaHash, resultSchemaBytes, resultType(full/raw),
truncated, reasoningChars, errorCode, errorMessage,
createdAt, completedAt
```

### 9.3 `ai_page_drafts`

```text
_id, userId, conversationId, pageId, scene,
status(draft/confirmed/rejected/superseded),
planJson, parentPlanId, round, answersJson, feedback, basePlanJson, warningsJson,
createdAt, updatedAt, expiresAt(TTL 7 天)
```

### 9.4 索引

`AiMongoIndexInitializer` 显式创建：

- `ai_conversations {userId:1, deleted:1, lastMessageAt:-1}`
- `ai_conversations {userId:1, pageId:1, lastMessageAt:-1}`
- `ai_messages {conversationId:1, createdAt:1}`
- `ai_page_drafts {expiresAt:1}`（TTL，7 天自动清理）

`spring.data.mongodb.auto-index-creation=false`；Mongo 不可用时只告警，不阻塞启动。

### 9.5 刻意不做的

- 不保存用户上传的输入 PageSchema，只记 `pageId` / `schemaHash` / 字节数；
- 不保存 `reasoning_content` 原文，只存 `reasoningChars`；
- 会话软删，消息保留；
- 不做 TTL，避免误删历史。

### 9.5 会话接口

| 方法/路径 | 说明 |
| --- | --- |
| `POST /api/ai/conversations/list` | 当前用户会话分页，按 `lastMessageAt` 倒序 |
| `GET /api/ai/conversations/detail?id=` | 最近 200 条消息（先倒序取 201 再反转），`hasMore` |
| `POST /api/ai/conversations/rename` | 标题 ≤100 字符 |
| `POST /api/ai/conversations/delete` | 软删除 |

所有查询按 `userId` 隔离，查不到统一 1100，不泄露存在性。

---

## 10. 配额与并发

### 10.1 Redis Key

| Key | 用途 | TTL |
| --- | --- | --- |
| `ai:quota:req:{userId}:{yyyyMMdd}` | 当日请求数 | 次日 02:00 |
| `ai:quota:tok:{userId}:{yyyyMMdd}` | 当日 token 数（含 reasoning） | 次日 02:00 |
| `ai:lock:stream:{userId}` | 单用户单流锁（随机 token，心跳续期） | 120s |

### 10.2 机制

- `acquire` 用一段 Lua **原子**完成：查锁 → 查请求/token 配额 → `SET NX PX` 锁 → `INCR` 请求数；
- 返回 `-2` 锁占用、`-1` 配额超限、`1` 成功；
- `release` 用 compare-and-delete，避免锁过期后误删新请求的锁；
- token 数在流结束时累加（优先用上游 usage，缺失时按字符数估算并标 `usageEstimated`）；
- Redis 异常默认 **fail-open**（记 WARN 放行），可通过 `ai.limits.fail-open=false` 改为 fail-closed；
- 全局并发用本地 `Semaphore`（默认 50/实例），多实例不共享。

默认配额：每人每天 **200 次 / 200 万 tokens**、**单用户同时只能有一条流**。

---

## 11. 配置体系

`AiProperties` 映射 `ai.*`：

| 配置 | 默认 | 说明 |
| --- | --- | --- |
| `ai.enabled` | `true` | 总开关 |
| `ai.provider.base-url` | `http://192.168.9.188:13000/v1` | 标准对话接口上游，可任意替换 |
| `ai.provider.chat-path` | `/chat/completions` | 拼接在 base-url 后 |
| `ai.provider.api-key` | `${AI_API_KEY:${DEEPSEEK_API_KEY:}}` | 只从环境变量/Nacos 注入 |
| `ai.provider.connect-timeout` | 5s | 连接超时 |
| `ai.provider.response-timeout` | 60s | 首字节/响应头 |
| `ai.provider.idle-timeout` | 60s | 两个 chunk 之间 |
| `ai.provider.stream-timeout` | 180s | 整条流上限 |
| `ai.provider.host-allowlist` | 空 | 为空信任当前 base-url；非空时防 SSRF |
| `ai.models.default-model` | 空（取 `allowed` 第一个） | 可换任意兼容模型 |
| `ai.models.allowed` | 示例三个模型 | 逗号分隔白名单；为空不限制，第一个作为默认 |
| `ai.stream.*` | 见 §7 | delta 限速 |
| `ai.scenes.*.max-tokens` | 页面 131072 / 结构化 8192–12288 | **包含 reasoning token** |
| `ai.scenes.*.temperature` | 0.2（个别 0.3/0.5） | |
| `ai.scenes.*.json-mode` | true | 上游 `response_format=json_object` |
| `ai.limits.max-input-chars` | 60000 | 用户指令字符上限 |
| `ai.limits.max-context-bytes` | 131072 | context JSON 字节上限 |
| `ai.limits.max-schema-bytes` | 262144 | 输出 schema 字节上限（超限只告警） |
| `ai.limits.max-history-messages` / `max-history-chars` | 8 / 12000 | 历史窗口 |
| `ai.limits.daily-requests` / `daily-tokens` | 200 / 2000000 | 每用户每日配额 |
| `ai.limits.stream-lock-ttl` | 120s | 单用户流锁 TTL（心跳每 15s 续期） |
| `ai.limits.max-concurrent-streams` | 50 | **每实例**信号量并发上限 |
| `ai.limits.heartbeat-seconds` | 15 | ping 间隔 |
| `ai.mongo.ensure-indexes` | true | 启动建索引 |

### ⚠️ 两份配置

- `free-ai/src/main/resources/application.yml`
- `docs/nacos/free-ai.yml`（Nacos 会覆盖本地）

**改配置必须两处都改，并把 Nacos 那份导入控制台。** 新增场景时如果忘记导入，`SceneRegistry` 启动校验会直接失败。

---

## 12. 上游调用

`HttpChatProvider` 用 WebClient 发流式请求：

```json
{
  "model": "deepseek-flash",
  "messages": [],
  "stream": true,
  "stream_options": { "include_usage": true },
  "temperature": 0.2,
  "max_tokens": 131072,
  "response_format": { "type": "json_object" }
}
```

- 解析 `ServerSentEvent`，`ChatChunkParser` 处理 `delta.content`、`delta.reasoning_content`、usage-only chunk、`[DONE]`；
- `takeUntil(ChatChunk::isDone)` 结束；
- 非 2xx 包成 `UpstreamException`，由 `UpstreamErrorMapper` 映射成固定文案：
  - 401/403 → “AI 服务鉴权失败，请联系管理员”
  - 402 → “AI 服务额度不足”
  - 429/5xx/超时 → 可重试的“AI 服务繁忙/暂不可用”
- 上游错误 body 只用于内部映射，不原样透出。

实测：`deepseek-flash` 一次请求可输出 18.8k tokens 且 `finish_reason=stop`；`max_tokens` 包含推理 token，所以页面场景给了 131072。

---

## 13. 安全边界

- **鉴权只在网关**：业务服务信任 `X-User-Id`，因此 free-ai 不发布宿主端口；
- **密钥**：只从 `AI_API_KEY` 注入，仓库只保留 `${AI_API_KEY:}` 占位；缺失时服务照常启动，`/config` 返回 `enabled=false`；
- **日志**：不打印 prompt / 页面内容 / Authorization，只记 userId、conversationId、scene、tokens、耗时、错误码；
- **SSRF**：`base-url` 的 host 必须在 `host-allowlist` 内；`allow-insecure-base-url=true` 仅因内网 HTTP，生产应改 HTTPS 并关闭；
- **不可信输出**：AI 返回的 `result.schema` 是候选结果；页面场景会做结构 + 引用校验并在
  `done.result.validation` 返回明细，但 `validated=true` 不担保渲染正确或业务语义，前端保存前仍需自校验；
- **前端传输**：必须用 `fetch` 读流并判断 `Content-Type`，`EventSource` 不能用；
- **反向代理**：前置 Nginx/SLB 必须 `proxy_buffering off` 并放大读超时，否则 SSE 会变成一次性整包。

---

## 14. 测试、构建与本地运行

### 14.1 测试

```bash
# 全部 free-ai 测试（当前 48 个）
mvn -pl free-ai -am test

# 单个测试类
mvn -pl free-ai -am test -Dtest=DeltaPacerTest -Dsurefire.failIfNoSpecifiedTests=false
```

覆盖：

| 测试类 | 覆盖点 |
| --- | --- |
| `ResultParserTest` | 代码围栏、前后缀、双重编码、非法 JSON → raw、结构化对象/数组 |
| `PromptAssemblerTest` | 上下文作为数据、历史过滤、size 上限、prompt 版本 hash |
| `DeltaPacerTest` | 切片顺序、积压全量、发送失败、延迟预算 |
| `PagePlanServiceTest` | Plan 草稿状态流转、再规划父版本、引用校正 |
| `PageSchemaValidatorTest` | 结构 / 元素 id / 组件类型 / 资源引用校验与降级 |

### 14.2 构建

```bash
mvn -pl free-ai -am package -DskipTests
# 产物：free-ai/target/free-ai-0.0.1-SNAPSHOT.jar
```

### 14.3 本地运行

```bash
# 密钥只在当前进程环境里设置，不要写进仓库/配置文件
AI_API_KEY=... mvn -pl free-ai spring-boot:run
```

运行时环境变量：

| 变量 | 说明 |
| --- | --- |
| `SERVER_PORT` | 默认 8083 |
| `MONGO_HOST` / `MONGO_PORT` | 默认 127.0.0.1:27017 |
| `REDIS_HOST` / `REDIS_PORT` | 默认 127.0.0.1:6379 |
| `NACOS_ADDR` / `NACOS_NAMESPACE` | Nacos 地址与命名空间 |
| `AI_BASE_URL` | 上游网关（标准对话接口协议） |
| `AI_API_KEY` | 上游密钥；旧名 `DEEPSEEK_API_KEY` 可回退 |
| `AI_PROVIDER_NAME` | `/api/ai/config` 展示名，默认 `chat-completions` |
| `AI_CHAT_PATH` | 对话路径，默认 `/chat/completions` |
| `AI_DEFAULT_MODEL` | 默认模型；为空时取 `AI_MODELS` 的第一个 |
| `AI_MODELS` | 逗号分隔的模型白名单 |
| `AI_HOST_ALLOWLIST` | 逗号分隔的 host；为空信任当前 `AI_BASE_URL` |
| `AI_ALLOW_INSECURE_BASE_URL` | 内网 HTTP 时 `true`；HTTPS 上游建议 `false` |
| `AI_ENABLED` | 总开关 |
| `AI_API_KEY` | 上游密钥 |

### 14.4 部署检查清单

1. 重新导入 `docs/nacos/free-ai.yml`；
2. 部署新 jar；
3. 确认 `GET /api/ai/config` 的 `scenes` 包含 15 个场景、`enabled=true`；
4. 网关无需改动（`/api/ai/**` 路由已存在）；
5. 检查 Nginx/SLB 已关闭响应缓冲。

---

## 15. 当前限制与已知坑

1. **180s 总超时**：即使 `max_tokens=131072`，生成超过 180s 仍会发 `error`。要放开需同时调 `ai.provider.stream-timeout` 和网关 240s 路由超时，并和前端确认 `timeoutSeconds`。
2. **限速有预算**：`max-extra-delay=15s` / `max-buffer-chars=4096` 用完后会全量下发，大结果后半段仍可能爆发式到达。
3. **prompt 不热更新**：`PromptService` 是 classpath 缓存，改 prompt 必须重新打包重启。
4. **只注册候选 code 的第一个**：前端清单里一个场景有多个候选 code，目前只注册第一个（精确匹配能命中）。
5. **无细粒度权限**：全仓 `@RequirePerm` 零使用，free-ai 同样只靠网关 JWT；后续可加 `ai:chat`。
6. **无网关限流**：全靠 free-ai 自己的 Redis 配额和本地信号量；多实例时信号量不共享。
7. **大页面可能仍截断**：整份 PageSchema 回吐（`elements` + `elementsMap` 含样式/事件）本身就很重；截断时 `done.truncated=true`，前端禁止直接应用。
8. **`reasoning` 不持久化原文**：历史接口只返回 `reasoningChars`。
9. **Nacos 双份配置**：漏改/漏导入是线上最常见的启动失败原因。
10. **失败重试**：前端应根据 `error.retryable` 决定是否重试；总超时与上游 5xx 可重试，参数类错误不建议重试。

---

## 16. 相关文档

| 文档 | 内容 |
| --- | --- |
| `docs/AI大模型服务设计文档.md` | 架构、SSE、场景、配额、安全的权威设计 |
| `docs/AI前端对接文档.md` | 前端接入、类型、校验、错误重试、常见坑 |
| `docs/free-ai模块功能与技术说明.md` | 模块级实现说明 |
| `docs/SpringCloud后端服务设计文档.md` | 整体架构与部署 |
| `CLAUDE.md` | 仓库级约定与 AI 要点速查 |
