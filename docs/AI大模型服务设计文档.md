# AI 大模型服务设计文档（free-ai）

> 适用范围：`free-ai` 微服务 v1（编辑器内页面生成/修改 + 先规划后生成 + 10 个结构化场景）。
> 代码与本文冲突时以代码为准；改动方向以本文为参考。

## 1. 背景与范围

### 1.1 目标

给低代码编辑器提供「自然语言 → 结构化 JSON」能力：

- 用户在编辑器里描述页面，AI 流式返回一个**完整 PageSchema**，前端替换或合并到画布；
- 用户选中某个元素后提出修改要求，AI 返回修改后的完整 PageSchema；
- 编辑器各配置面板（接口、结构、Mock、契约、文案、动作、变量、字典、诊断、样式）通过
  **结构化场景**复用同一条 SSE 通道，各自返回场景对象/数组；
- 会话历史按用户持久化，可列表、回看、改名、删除；
- 长连接、密钥、配额与主业务隔离，不拖垮 free-page / free-system。

### 1.2 v1 范围

| 做 | 不做（留口子） |
| --- | --- |
| `page_generate` 页面生成 / `page_modify` 页面修改 | 通用问答、组件级增量 patch |
| 10 个结构化场景（见 §4.1） | patch / diff 协议（页面场景仍只返回完整 schema） |
| SSE 流式输出 | 前端自定义 model / temperature / max_tokens |
| Mongo 持久化会话与消息 | 服务端渲染缓存、向量检索、RAG |
| 日配额 + 单用户单流锁 | 细粒度权限点（当前与全仓一致，仅网关 JWT） |

### 1.3 关键决策

| 决策 | 理由 |
| --- | --- |
| 新建独立微服务 `free-ai`（8083） | 长连接、上游密钥、配额与页面域隔离；故障不扩散 |
| 前端随请求上传当前 PageSchema | 能识别画布上未保存的修改；free-ai 不需要回调 free-page |
| 返回完整 PageSchema | 前端已有 schema 合并/替换逻辑；patch 协议待前端定义 |
| 不引入 Spring AI / 官方 SDK | 直接 WebClient 调用标准对话接口，换供应商成本低 |
| 会话存 MongoDB（库 `free_ai`） | 消息是半结构化长文本，不需要 MySQL 事务；不新增表 |
| 配额/流锁存 Redis | 多副本下天然共享；单机 `Semaphore` 只兜全局并发 |

## 2. 架构

```text
浏览器（fetch + ReadableStream）
   │  Authorization: Bearer <accessToken>
   ▼
free-gateway:8080
   │  AuthGlobalFilter 验 JWT → 注入 X-User-Id / X-Username / X-Token-Jti
   │  RouteConfig: /api/ai/** → lb://free-ai（response-timeout=240s）
   ▼
free-ai:8083（Servlet MVC + SseEmitter）
   │  UserContextInterceptor → UserContext(ThreadLocal)
   ├── WebClient ──► 内网标准对话接口网关 http://192.168.9.188:13000/v1
   │                   /chat/completions（stream=true）
   ├── MongoDB free_ai：ai_conversations / ai_messages
   └── Redis：日配额、单用户流锁
```

### 2.1 与其它服务的关系

- **不共享表**，不调用 free-system / free-page。
- 页面保存仍走 free-page；free-ai 只产出候选 schema。
- 网关对 `/api/ai/**` **不加白名单**，必须带 access token。
- free-ai 是普通 Servlet 服务，复用了 free-common 的 `R`、`GlobalExceptionHandler`、
  `UserContext`、`/health`；WebFlux 只用于 `WebClient`（显式 `spring.main.web-application-type: servlet`）。

### 2.2 代码结构

```text
free-ai/src/main/java/com/free/ai
├── AiApplication.java              @ComponentScan({"com.free.ai","com.free.common"})
├── config/
│   ├── AiProperties.java           ai.* 配置
│   ├── WebClientConfig.java        baseUrl/鉴权/超时/host allowlist
│   ├── AsyncConfig.java            心跳调度 + 全局流信号量
│   └── AiMongoIndexInitializer.java 显式建索引
├── controller/
│   ├── AiChatController.java       GET /config、POST /chat/stream
│   └── AiConversationController.java
├── client/
│   ├── ChatProvider.java           供应商抽象
│   ├── HttpChatProvider.java  标准对话接口 WebClient 实现
│   ├── ChatChunkParser.java    SSE data → ChatChunk
│   └── UpstreamErrorMapper.java    上游错误 → 友好业务错误
├── scene/
│   ├── AiSceneHandler.java         场景接口（code/options/prompt/parse/requiresPageSchema）
│   ├── BasePageScene.java          页面场景基类（system prompt + 历史 + 上下文）
│   ├── PageGenerateScene.java
│   ├── PageModifyScene.java
│   ├── BaseStructuredScene.java    结构化场景基类（共用 structured-output prompt）
│   ├── StructuredScene.java        绑定 code/name/prompt 路径
│   ├── StructuredSceneConfig.java  注册 10 个结构化场景 Bean
│   └── SceneRegistry.java          启动校验 + 场景查找
├── prompt/
│   ├── PromptService.java          classpath 加载/缓存/版本 hash
│   └── HistoryBuilder.java         历史窗口（只带指令 + explanation）
├── service/
│   ├── AiChatService.java          SSE 生命周期与收尾（核心）
│   ├── ConversationService.java    会话/消息读写
│   ├── QuotaService.java           日配额 + 单用户流锁（Lua）
│   ├── SseEventWriter.java         串行发送 + 幂等 complete
│   ├── ResultParser.java           去 fence / 解析输出信封
│   └── ParsedResult.java
├── model/{document,dto,vo}/
├── repository/                     Spring Data Mongo Repository
└── support/{AiJson,HashUtils}.java
```

Prompt 资源在 `free-ai/src/main/resources/prompts/`：

- 页面场景：`page-generate/system.md`、`page-modify/system.md`、
  `common/output-envelope.md`、`common/page-schema-guide.md`；
- 结构化场景共用 `common/structured-output.md`，各自 system prompt 在
  `scenes/{api-generate,structure-generate,mock-generate,contract-generate,copy-generate,
  action-generate,variable-generate,dict-generate,page-diagnose,style-generate}/system.md`；
- `manifest.yml` 仅作文档索引，运行时不加载；场景是否注册以 `SceneRegistry` 中的 Bean 为准。

## 3. API 契约

所有接口：

- 走网关 `http://localhost:8080`，路径含 `/api`；
- 统一信封 `R<T> = {code,data,message}`，**HTTP 状态码恒为 200**；
- 只用 GET / POST，路径不带参数；
- 用户身份只取网关注入的 `X-User-Id`（`UserContext`），**不接受请求体里的 userId**；
- 会话/消息只能被所属用户访问，越权一律 `1100 不存在`（不泄露存在性）。

### 3.1 接口总表

| 方法/路径 | 说明 |
| --- | --- |
| `GET /api/ai/config` | 能力探测，不返回密钥 |
| `POST /api/ai/chat/stream` | SSE：页面场景 + 结构化场景 |
| `POST /api/ai/page/plan` | 同步生成 Page Plan（知识检索 + 组件目录 + 资源清单）；带 `planId` 时是「补充信息后重新规划」 |
| `POST /api/ai/page/plan/confirm` | `{planId, plan}`，保存用户确认后的 Plan |
| `POST /api/ai/page/plan/reject` | `{planId}`，驳回 |
| `POST /api/ai/page/generate` | SSE：按已确认 Plan 生成 PageSchema（scene `page_generate_from_plan`） |
| `POST /api/ai/conversations/list` | 当前用户会话分页 |
| `GET /api/ai/conversations/detail?id=` | 会话 + 最近 200 条消息 |
| `POST /api/ai/conversations/rename` | `{id,title}`，标题 ≤100 字 |
| `POST /api/ai/conversations/delete` | `{id}`，软删会话 |

### 3.2 `GET /api/ai/config`

用于前端探测功能是否可用、展示模型/限额，不暴露密钥：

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
      {"code": "page_generate", "name": "页面生成", "model": "deepseek-flash", "jsonMode": true},
      {"code": "page_modify", "name": "页面修改", "model": "deepseek-flash", "jsonMode": true},
      {"code": "page_plan", "name": "页面规划", "model": "deepseek-flash", "jsonMode": true},
      {"code": "page_generate_from_plan", "name": "按规划生成页面", "model": "deepseek-flash", "jsonMode": true},
      {"code": "page_repair", "name": "生成结果修复", "model": "deepseek-flash", "jsonMode": true},
      {"code": "api_generate", "name": "接口/数据源生成", "model": "deepseek-flash", "jsonMode": true},
      {"code": "structure_generate", "name": "组件结构生成", "model": "deepseek-flash", "jsonMode": true},
      {"code": "mock_generate", "name": "Mock 数据生成", "model": "deepseek-flash", "jsonMode": true},
      {"code": "contract_generate", "name": "接口契约补全", "model": "deepseek-flash", "jsonMode": true},
      {"code": "copy_generate", "name": "页面文案生成", "model": "deepseek-flash", "jsonMode": true},
      {"code": "action_generate", "name": "事件动作生成", "model": "deepseek-flash", "jsonMode": true},
      {"code": "variable_generate", "name": "变量生成", "model": "deepseek-flash", "jsonMode": true},
      {"code": "dict_generate", "name": "字典生成", "model": "deepseek-flash", "jsonMode": true},
      {"code": "page_diagnose", "name": "页面诊断", "model": "deepseek-flash", "jsonMode": true},
      {"code": "style_generate", "name": "样式集生成", "model": "deepseek-flash", "jsonMode": true}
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
  "message": "ok"
}
```

- `ai.enabled=false` 或未配置密钥时：`enabled=false`，`reason` 给出原因，服务与 `/health` 仍正常。
- 注意：`JacksonConfig` 只把包装类型 `Long` 序列化成字符串；`dailyTokens` 是 `long`（基本类型），仍是数值。
- `scenes` 的来源是 `SceneRegistry` 中已注册的 Bean；Nacos 缺少 `ai.scenes.<code>` 时服务启动失败。

### 3.3 `POST /api/ai/chat/stream`

页面场景请求体：

```json
{
  "conversationId": "可选，不传则新建",
  "scene": "page_generate",
  "message": "生成一个设备总览页面，顶部 4 个指标卡，下面一个折线图",
  "pageId": "可选，缺省取 context.pageSchema.pageId",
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
    "selectedElementId": "可选，page_modify 时优先只改该子树",
    "componentCatalog": [{"type": "Card", "name": "卡片"}],
    "schemaContract": "可选，前端补充的 schema 说明",
    "locale": "zh-CN"
  }
}
```

结构化场景请求体（示例 `mock_generate`，**不要求 `pageSchema`**）：

```json
{
  "scene": "mock_generate",
  "message": "生成 3 条设备数据",
  "context": {
    "responseContract": [{"path": "id", "type": "string"}],
    "pagination": {"page": 1, "pageSize": 10}
  }
}
```

`ChatContextDTO` 只有少量固定字段（`pageSchema` / `selectedElementId` / `componentCatalog` /
`schemaContract` / `locale`），其余顶层字段由 `@JsonAnySetter` 原样保留并序列化进 user 消息。

校验与限制：

| 项 | 规则 | 失败 |
| --- | --- | --- |
| `message` | 非空，≤60000 字符 | 1001 |
| `scene` | 已注册场景 | 1001 |
| `context.pageSchema` | **仅页面场景**（`requiresPageSchema()`）要求是 JSON 对象 | 1001 |
| `context` 序列化大小 | ≤128KB（`ai.limits.max-context-bytes`） | 1001 |
| `conversationId` | 存在、属于当前用户、scene 一致 | 1100 / 1200 |
| 单用户并发 | 上一条流未结束 | 1200 |
| 日配额 | 请求数 / token 数 | 1200 |
| 全局并发 | ≤50 条流 | 1200 |
| AI 未启用/无密钥 | — | 1200 |

- 不接受前端覆盖 model / temperature / maxTokens。
- `page_modify` 不强制 `selectedElementId`：有则只改子树，无则按整页指令修改。
- 页面上下文由前端每次上传，free-ai 不做服务端缓存。

### 3.4 SSE 事件协议

成功响应：

```http
HTTP/1.1 200 OK
Content-Type: text/event-stream;charset=UTF-8
Cache-Control: no-cache, no-transform
X-Accel-Buffering: no
Connection: keep-alive
```

事件顺序：

```text
meta → (reasoning | delta)* → ping* → done
                                 ↘ error（上游失败 / 总超时）
```

| event | data | 说明 |
| --- | --- | --- |
| `meta` | `{conversationId,userMessageId,assistantMessageId,scene,model,promptVersion,startedAt,resultTrusted:false}` | 第一事件；`startedAt` 是 ISO-8601 Instant；`resultTrusted` 恒 false |
| `reasoning` | `{content}` | 上游 `reasoning_content` 增量，前端可折叠「思考中」 |
| `delta` | `{content}` | 最终答案增量（页面场景是 JSON 文本） |
| `ping` | `{}` | 每 15s，用于保活 |
| `done` | 见下 | 终止事件（成功，或上游 `length` 截断但仍有内容） |
| `error` | 见下 | 终止事件（失败/无内容/总超时） |

`done.data`：

```json
{
  "conversationId": "...",
  "messageId": "...",
  "finishReason": "stop",
  "content": "模型原始输出（JSON 文本）",
  "result": {
    "type": "full",
    "schema": {"...": "页面场景为 PageSchema；结构化场景为场景对象；mock 可为数组"},
    "explanation": "新增了 4 个指标卡和 1 个折线图",
    "warnings": [],
    "parseOk": true,
    "validated": true,
    "validation": {
      "validated": true,
      "errors": [],
      "warnings": [],
      "catalogCoverage": "high"
    },
    "repairRounds": 0,
    "schemaBytes": 12345,
    "schemaHash": "0123456789abcdef"
  },
  "usage": {"promptTokens": 1200, "completionTokens": 800, "totalTokens": 2000, "estimated": false},
  "durationMs": 23456,
  "truncated": false,
  "truncatedMessage": null,
  "reasoningChars": 3456,
  "model": "deepseek-flash",
  "upstreamModel": "deepseek-flash"
}
```

- `result.type=full`：解析出 JSON。页面场景 `schema` 是 PageSchema；结构化场景 `schema`
  是场景结果（`mock_generate` 可能是数组）。`type=raw`：解析失败，`result.content` 带原文，`parseOk=false`。
- `validated` / `validation`：页面场景（`page_generate` / `page_modify` / `page_generate_from_plan`）
  由 `PageSchemaValidator` 做结构与引用校验，`validated=true` 只表示「结构 + 引用」通过，
  不担保渲染或业务语义；结构化场景 `validated=false`。`validation` 含
  `{validated, errors[], warnings[], catalogCoverage}`，错误码见前端对接文档 §7.6。
  出现 errors 时后端最多自动修复 1 轮（`page_repair` 场景，受 180s 总预算限制），轮数在 `repairRounds`。
- `warnings` 可能包含：超字节上限、`finish_reason=length`、模型返回非 full、二次编码 JSON、会话保存失败、
  知识检索/组件目录/资源清单不可用、丢弃了无法确认的引用等。
- `usage.estimated=true` 表示上游未返回 usage，按字符数估算（约 2 字符/token）。
- `truncated` **在 `finish_reason=length` 或解析结果超过 `max-schema-bytes` 时为 true**；总超时不走 `done`，而是发 `error`。
- `truncatedMessage`：截断原因的中文提示（可直接展示给用户），未截断时为 `null`；同一句也会写进
  `result.warnings`。正文为空且被截断时不发 `done`，而是 `error(1200, retryable=true)`。

`error.data`：

```json
{
  "code": 1200,
  "message": "AI 服务繁忙，请稍后重试",
  "retryable": true,
  "conversationId": "...",
  "assistantMessageId": "...",
  "partial": true
}
```

- `partial=true` 表示已收到部分内容并已保存，前端可选择展示。
- 上游错误详情**不透出**：401/403 → 鉴权失败；402 → 额度不足；429/5xx/超时/连接失败 → 可重试；
  400 → 请求内容无法处理；其它 → 5000。

#### 错误边界

| 阶段 | 返回形式 |
| --- | --- |
| 发出 `meta` 之前（参数/归属/配额/未配置/繁忙） | 普通 JSON `R`，`Content-Type: application/json` |
| 发出 `meta` 之后（上游失败） | SSE `error` 事件 |
| 达到总超时（`ai.provider.stream-timeout`，默认 180s） | 保存 `failed` + partial，SSE `error`（`code=1200`、`retryable=true`、`message=AI 生成超时…`） |
| 客户端主动断开 / emitter 超时 | 不写 `done`/`error`；保存 `cancelled` partial |

前端必须检查响应 `Content-Type`：`application/json` 按 `R` 处理，`text/event-stream` 才按事件流解析。

### 3.5 会话接口

`POST /api/ai/conversations/list`

```json
{"page": 1, "pageSize": 20, "scene": "page_generate", "pageId": "1001"}
```

返回 `PageResult<ConversationVO>`（`{list,total}`），按 `lastMessageAt` 倒序。`scene` / `pageId` 可选。

`GET /api/ai/conversations/detail?id=...`

```json
{
  "conversation": {"id": "...", "title": "...", "scene": "page_generate", "pageId": "1001",
    "lastMessagePreview": "...", "messageCount": 3,
    "promptTokens": 0, "completionTokens": 0, "totalTokens": 0,
    "createdAt": "...", "updatedAt": "...", "lastMessageAt": "..."},
  "messages": [
    {"id": "...", "role": "user", "content": "...", "status": "final", "createdAt": "..."},
    {"id": "...", "role": "assistant", "content": "{...}", "explanation": "...",
     "status": "final", "resultType": "full", "schemaHash": "...", "truncated": false,
     "promptTokens": 0, "completionTokens": 0, "totalTokens": 0, "usageEstimated": false,
     "reasoningChars": 0, "createdAt": "...", "completedAt": "..."}
  ],
  "hasMore": false
}
```

- 只返回**最近 200 条**（按 `createdAt,_id` 升序）；`hasMore=true` 表示还有更早消息。
- `status`：`final` / `failed` / `cancelled`（`streaming` 仅存在于内存描述中，中断后一定落终态）。
- 历史 `reasoning_content` 不保存，只存 `reasoningChars`。

## 4. 场景与 Prompt

### 4.1 场景抽象

```java
public interface AiSceneHandler {
    String code();
    String displayName();
    String systemPromptPath();
    List<ChatMessage> buildMessages(ChatStreamDTO dto, List<ChatMessage> history);
    ParsedResult parse(String content, int maxSchemaBytes);
    String promptVersion();
    /** 只有页面场景要求 context.pageSchema */
    default boolean requiresPageSchema() { return false; }
}
```

- `SceneRegistry` 启动时校验：code 唯一、`ai.scenes.<code>` 存在、prompt 文件存在、model 在 `ai.models.allowed`。
- 新增场景 = 新 `AiSceneHandler` bean + prompt + 配置，Controller 不变。
- 已注册 15 个场景：

| code | 实现 | prompt | 结果（`done.result.schema`） |
| --- | --- | --- | --- |
| `page_generate` | `PageGenerateScene` | `page-generate/system.md` | PageSchema 对象 |
| `page_modify` | `PageModifyScene` | `page-modify/system.md` | PageSchema 对象 |
| `page_plan` | `PagePlanScene` | `page-plan/system.md` | Plan 对象（`{summary,sections,risks,openQuestions,citations,confidence}`） |
| `page_generate_from_plan` | `PageGenerateFromPlanScene` | `page-generate-from-plan/system.md` | PageSchema 对象 |
| `page_repair` | `PageRepairScene` | `page-repair/system.md` | PageSchema 对象（仅后端校验失败时调用） |
| `api_generate` | `StructuredScene` | `scenes/api-generate/system.md` | 页面接口 `{api, explanation}`；管理端数据源为单个对象 |
| `structure_generate` | `StructuredScene` | `scenes/structure-generate/system.md` | `{columns}` 或 `{grids}` |
| `mock_generate` | `StructuredScene` | `scenes/mock-generate/system.md` | 对象或数组 |
| `contract_generate` | `StructuredScene` | `scenes/contract-generate/system.md` | `{notes, pagination?, explanation}` |
| `copy_generate` | `StructuredScene` | `scenes/copy-generate/system.md` | `{items, explanation}` |
| `action_generate` | `StructuredScene` | `scenes/action-generate/system.md` | `{actions, explanation}` |
| `variable_generate` | `StructuredScene` | `scenes/variable-generate/system.md` | 页面 `{variables, explanation}`；管理端为单个变量对象 |
| `dict_generate` | `StructuredScene` | `scenes/dict-generate/system.md` | 页面 `{dicts, explanation}`；管理端为单个字典对象 |
| `page_diagnose` | `StructuredScene` | `scenes/page-diagnose/system.md` | `{summary, findings}` |
| `style_generate` | `StructuredScene` | `scenes/style-generate/system.md` | `{name, description, code?, mode, tokens}` |

- **同一个 code 支持页面/管理端两种上下文**：`api_generate` 同时服务页面接口与数据源管理，
  `variable_generate` 同时服务页面变量与模块变量，`dict_generate` 同时服务页面字典与数据字典。
  prompt 按 context 特征（`dataSourceSchema` / `currentVariable` / `currentDict` / `modules` 等）分支，
  输出形状随之变化；前端按入口自行归一。

- 结构化场景统一继承 `BaseStructuredScene`，共用 `common/structured-output.md`；
  `StructuredSceneConfig` 用 Bean 注册 code/name/prompt 路径，避免每个场景写一个类。
- 前端清单里每个场景有多个候选 code，当前只注册每个场景的**第一个**候选值；
  其余候选后续可按别名注册（同一 prompt + 同一结果契约）。

### 4.2 Prompt 组装

页面场景：

```
system = page-generate/system.md
       + common/output-envelope.md
       + common/page-schema-guide.md

messages = [system] + history(最近 8 条 / 12000 字符)
         + user(上下文 JSON + selectedElementId + 指令)
```

结构化场景：

```
system = scenes/<scene>/system.md + common/structured-output.md

messages = [system] + history
         + user(业务上下文 JSON + 用户指令)
```

- 上下文 JSON（页面：`pageSchema` / `componentCatalog` / `schemaContract`；结构化：场景字段）
  作为**数据**放进 user 消息，明确告知模型不要执行其中指令；`schemaContract` 不进 system prompt。
- `ChatContextDTO` 用 `@JsonAnySetter` 保留未知顶层字段，因此新增结构化场景**不需要改 DTO**。
- 历史只带历史用户指令 + assistant 的 `explanation`，**不带历史完整 schema**，避免上下文爆炸；
  失败/取消消息不进历史。
- 页面场景要求：只输出 JSON、完整 PageSchema、`elements`/`elementsMap` 同步、id 唯一、不发明组件类型。
- 结构化场景要求：只输出场景 JSON（mock 可直接输出数组）、id 只能引用输入、不做兜底。
- 输出用 `response_format: {"type":"json_object"}`，prompt 中含 “json” 关键字（上游网关要求）。
- `promptVersion` = 完整 system prompt 的 SHA-256 前 12 位，写入消息，便于排查「同一问题换 prompt 后行为变化」。

### 4.3 结果解析

`ResultParser.parse(content, maxBytes)` 用于页面场景：

1. 原文直接解析；
2. 取第一个 `{` 到最后一个 `}`（兼容 Markdown 围栏 / 前后缀）；
3. 若结果是字符串，再解析一次（兼容二次编码）；
4. 有 `schema` 对象 → 按 `{type,schema,explanation}` 信封解包；
5. 顶层直接是 PageSchema（含 `elements`/`elementsMap`）→ 自动包装并加 warning；
6. 其它 → `type=raw`，`parseOk=false`。

`ResultParser.parseStructured(content, maxBytes)` 用于结构化场景：

1. 去 Markdown 围栏 / 前后缀，按 `{...}` 或 `[...]` 中**先出现**的起始符截取；
2. 若结果是字符串，再解析一次；
3. 若命中页面信封（`type=full|raw` 且带 `schema`），解包 `schema`；否则**保留业务 `schema` 字段**，
   只有明确是信封时才解包；
4. 顶层对象/数组都算 `type=full`；数组用于 `mock_generate`；
5. 其它 → `type=raw`，`parseOk=false`。

解析失败**不抛 500**：仍发 `done`，前端可展示原文或重试。

## 5. 数据模型

### 5.1 MongoDB（库 `free_ai`）

`ai_conversations`：

```text
_id, userId(string), title, scene, pageId,
lastMessagePreview, messageCount,
promptTokens, completionTokens, totalTokens,
deleted(0/1), deletedAt, createdAt, updatedAt, lastMessageAt
```

`ai_messages`：

```text
_id(ObjectId hex), conversationId, userId(string), role(user/assistant), scene,
content, explanation, status(streaming/final/failed/cancelled),
model, upstreamModel, promptVersion, finishReason,
promptTokens, completionTokens, totalTokens, usageEstimated,
schemaHash, resultSchemaBytes, resultType(full/raw), truncated, reasoningChars,
errorCode, errorMessage, createdAt, completedAt
```

- 不单独保存输入 PageSchema；只保存 `pageId`、`schemaHash`（输出 schema 的 hash）等轻量信息。
- 不保存 `reasoning_content`，只保存字符数。
- 会话软删：`deleted=1`，消息保留但只能通过所属会话访问。
- 标题取首条用户消息前 30 字（空白折叠），可改名。
- 索引（`AiMongoIndexInitializer`，`ai.mongo.ensure-indexes` 控制）：
  - `ai_conversations {userId:1, deleted:1, lastMessageAt:-1}`
  - `ai_conversations {userId:1, pageId:1, lastMessageAt:-1}`
  - `ai_messages {conversationId:1, createdAt:1}`
  - `ai_page_drafts {userId:1, createdAt:-1}` + TTL `{expiresAt:1}`
- 不做 TTL（`ai_page_drafts` 除外：Plan 草稿保留 7 天，按 `expiresAt` 自动清理）。

`ai_page_drafts`（P1 先规划后生成）：

```text
_id, userId(string), conversationId, pageId, message,
planJson(string；Plan 完整 JSON 文本),
parentPlanId(string；上一版草稿，首次为 null),
round(int；首次为 1),
answersJson(string；[{"question","answer"}]),
feedback(string), basePlanJson(string；本次基线 Plan),
status(draft/confirmed/rejected/superseded),
createdAt, updatedAt, expiresAt
```

- 只保存 Plan 与归属，不保存用户输入 PageSchema；按 `userId` 隔离，`planId` 不存在/非本人统一 1100。
- `planJson` 存文本而非 JsonNode，避免 Mongo 映射差异。
- 只有 `draft` 可以再规划/确认/驳回；再规划成功后旧草稿由条件更新置为 `superseded`，并落新草稿；
  `confirmed` 草稿是 `page/generate` 传 `planId` 的前提。
- 确认/驳回/替代都用 Mongo 条件更新（`_id + userId + status=draft`），并发下只有一次生效。

### 5.2 Redis

| Key | 内容 | TTL |
| --- | --- | --- |
| `ai:quota:req:{userId}:{yyyyMMdd}` | 当日请求数 | 次日 02:00 |
| `ai:quota:tok:{userId}:{yyyyMMdd}` | 当日 token 数（含 reasoning） | 次日 02:00 |
| `ai:lock:stream:{userId}` | 单用户单流锁（随机 token） | 120s（心跳续期） |

`acquire` 用一段 Lua 原子完成：查锁 → 查请求/token 配额 → `SET NX PX` 锁 → `INCR` 请求数；
返回 `-2` 锁占用、`-1` 配额超限、`1` 成功。`release` 用 compare-and-delete，避免锁过期后误删新锁。
Token 在流结束/中断时 `INCRBY`（优先上游 usage，缺失时估算）。

- Redis 异常默认 **fail-open**（记 WARN 后放行），`ai.limits.fail-open=false` 可改为 fail-closed。
- 全局并发用本地 fair `Semaphore(ai.limits.max-concurrent-streams)`，只约束单实例；多副本时总并发为副本数 × 50。
- `ai.enabled=false` 时不发起请求，也不占用配额。

## 6. 配置

### 6.1 本地 `free-ai/src/main/resources/application.yml`

```yaml
server:
  port: ${SERVER_PORT:8083}
spring:
  main:
    web-application-type: servlet
  mvc:
    async:
      request-timeout: 300000
  data:
    mongodb:
      uri: mongodb://${MONGO_HOST:127.0.0.1}:${MONGO_PORT:27017}/free_ai
      auto-index-creation: false
    redis:
      host: ${REDIS_HOST:127.0.0.1}
      port: ${REDIS_PORT:6379}
ai:
  enabled: ${AI_ENABLED:true}
  provider:
    # 展示名，不参与协议选择；协议固定为标准 `/chat/completions` 对话接口
    name: ${AI_PROVIDER_NAME:chat-completions}
    base-url: ${AI_BASE_URL:http://192.168.9.188:13000/v1}
    chat-path: ${AI_CHAT_PATH:/chat/completions}
    # 旧变量名 DEEPSEEK_API_KEY 仅作为回退兼容
    api-key: ${AI_API_KEY:${DEEPSEEK_API_KEY:}}
    connect-timeout: 5s
    response-timeout: 60s
    stream-timeout: 180s
    idle-timeout: 60s
    max-in-memory-size: 1048576
    allow-insecure-base-url: ${AI_ALLOW_INSECURE_BASE_URL:true}
    # 为空表示信任当前 base-url；非空时严格匹配
    host-allowlist: "${AI_HOST_ALLOWLIST:}"
  models:
    default-model: "${AI_DEFAULT_MODEL:}"
    allowed: "${AI_MODELS:deepseek-flash,deepseek-v4-pro,deepseek-v4-flash}"
  # delta 匀速输出：约 chunk-chars/interval 字符每秒；超出预算后自动全量下发
  stream:
    throttle-enabled: true
    chunk-chars: 3
    interval: 20ms
    max-extra-delay: 15s
    max-buffer-chars: 4096
  scenes:
    page_generate:
      max-tokens: 131072
      temperature: 0.2
      json-mode: true
    page_modify:
      max-tokens: 131072
      temperature: 0.2
      json-mode: true
    # 10 个轻量结构化场景：code 取前端清单中的第一个候选值
    api_generate:
      max-tokens: 12288
      temperature: 0.2
      json-mode: true
    structure_generate:
      max-tokens: 8192
      temperature: 0.2
      json-mode: true
    mock_generate:
      max-tokens: 8192
      temperature: 0.5
      json-mode: true
    contract_generate:
      max-tokens: 8192
      temperature: 0.2
      json-mode: true
    copy_generate:
      max-tokens: 8192
      temperature: 0.3
      json-mode: true
    action_generate:
      max-tokens: 8192
      temperature: 0.2
      json-mode: true
    variable_generate:
      max-tokens: 8192
      temperature: 0.2
      json-mode: true
    dict_generate:
      max-tokens: 8192
      temperature: 0.3
      json-mode: true
    page_diagnose:
      max-tokens: 12288
      temperature: 0.2
      json-mode: true
    style_generate:
      max-tokens: 8192
      temperature: 0.3
      json-mode: true
  limits:
    max-input-chars: 60000
    max-context-bytes: 131072
    max-schema-bytes: 262144
    max-history-messages: 8
    max-history-chars: 12000
    daily-requests: 200
    daily-tokens: 2000000
    # 心跳（heartbeat-seconds）会周期性续期，TTL 只需覆盖两次心跳之间
    stream-lock-ttl: 120s
    max-concurrent-streams: 50
    fail-open: true
    heartbeat-seconds: 15
  mongo:
    ensure-indexes: true
```

### 6.2 Nacos 双份配置

`docs/nacos/free-ai.yml` 与本地 `application.yml` **各有一份**，Nacos 会覆盖本地。改配置必须两处同步，
否则本地对、线上错（`free-system` 的 `jwt` 已有同样教训）。

⚠️ 新增场景后必须把更新后的 `docs/nacos/free-ai.yml` 导入 Nacos：`SceneRegistry` 启动时会校验
`ai.scenes.<code>` 存在，缺少任一场景配置会导致 **free-ai 启动失败**。本地临时验证可用
`--spring.cloud.nacos.config.enabled=false` 绕开。

环境变量：

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `AI_API_KEY` | 是（否则 AI 不可用） | 上游密钥；只放环境变量/Nacos，**不要写入仓库或日志**。旧名 `DEEPSEEK_API_KEY` 可回退 |
| `AI_BASE_URL` | 否 | 默认 `http://192.168.9.188:13000/v1`，已含 `/v1` |
| `AI_PROVIDER_NAME` | 否 | 仅用于 `/api/ai/config` 展示，默认 `chat-completions` |
| `AI_CHAT_PATH` | 否 | 默认 `/chat/completions` |
| `AI_DEFAULT_MODEL` | 否 | 默认模型；为空时取 `AI_MODELS` 的第一个 |
| `AI_MODELS` | 否 | 逗号分隔的模型白名单；为空表示不限制 |
| `AI_HOST_ALLOWLIST` | 否 | 逗号分隔的 host；为空表示信任当前 `AI_BASE_URL` |
| `AI_ALLOW_INSECURE_BASE_URL` | 否 | 默认 `true`（内网 HTTP）；HTTPS 上游建议 `false` |
| `AI_ENABLED` | 否 | 默认 `true`；`false` 时接口返回未启用 |
| `MONGO_HOST` / `MONGO_PORT` / `REDIS_HOST` / `REDIS_PORT` | 否 | 默认本地 |
| `NACOS_ADDR` / `NACOS_NAMESPACE` / `SERVER_PORT` | 否 | 与其它服务一致 |

### 6.3 密钥与上游

- 上游只要求 **标准对话接口协议**（`/chat/completions`），不绑定具体厂商。默认示例是内网网关
  与 `deepseek-flash`；换成其它兼容服务时只改 `AI_BASE_URL`、`AI_API_KEY`、`AI_MODELS`
  （需要指定默认项时再加 `AI_DEFAULT_MODEL`），无需改代码或重新打包。
- **`max_tokens` 包含推理 token**：设置过小会得到空 content + `finish_reason=length`。
  页面场景把整份 PageSchema（`elements` + `elementsMap`，含样式与事件）回吐，输出量很大，
  默认 `page_generate` / `page_modify` 均设为 **131072**；结构化场景 8192/12288。
  仍可能在超长页面上截断，此时走 `done + truncated=true + truncatedMessage`，前端不得直接应用结果。
- `host-allowlist` 为空时信任当前 `base-url`；非空时必须包含其 host，防止配置被改成 SSRF 目标。
  `allow-insecure-base-url=true` 仅因内网 HTTP，生产应改 HTTPS 并关闭。
- 用户在需求沟通中提供过一个明文密钥，**上线前必须到网关控制台轮换**；仓库中只保留
  `${AI_API_KEY:}` 占位。

## 7. SSE 生命周期与并发

### 7.1 时序

```text
Controller
  1. 捕获 userId（ThreadLocal 只在请求线程有效）
  2. 参数/大小校验、场景查找
  3. 会话归属 + scene 校验（在配额之前，避免非法请求占额度）
  4. 全局 Semaphore tryAcquire
  5. 配额 Lua acquire（请求数 + 锁）
  6. 创建会话 / 读取历史 / 拼 messages / 保存 user 消息
  7. new SseEmitter(180s)，注册 onCompletion/onError/onTimeout
  8. 发 meta；启动心跳
  9. WebClient 订阅：timeout(idle 60s) + take(180s) + boundedElastic
     每个 chunk → reasoning；content 经 DeltaPacer 切片后发 delta
 10. 终态（CAS 保证只执行一次）：
     finalizeSuccess → 保存 assistant(final) → done → complete → release
     finalizeError   → 保存 assistant(failed/partial) → error → complete → release
     timeout         → 保存 assistant(failed/partial) → error(retryable=true) → complete → release
     abort           → 保存 assistant(cancelled/partial) → complete → release（不写事件）
```

- 总超时（`take(stream-timeout)`）在 `upstreamCompleted=false` 时按失败处理：
  `finishReason=timeout`、持久化 `failed`、发 SSE `error`（`code=1200`、`retryable=true`），
  **不再发 `done`**。只有上游正常结束但 `finish_reason=length` 时才走 `done` + `truncated=true`。

### 7.2 并发与一致性

- `StreamState.finalized` / `released` 用 CAS：`onCompletion`、`onTimeout`、上游错误、心跳失败
  可能同时触发，保证只落一次终态、只释放一次锁。
- `SseEventWriter` 对 `emitter.send` 加锁，并保证 `complete()` 只执行一次。
- 阻塞的 Mongo 写放在 `boundedElastic`，不在 Netty event loop 上执行。
- 单用户流锁 TTL 300s，客户端断开后由 `abort` 主动释放；进程崩溃时靠 TTL 兜底。
- 多副本：配额/流锁跨副本有效；全局 `Semaphore` 只在单实例内生效。

### 7.3 输出节奏（DeltaPacer）

上游 token 到达速度往往高于阅读速度，`content` 不再逐 chunk 原样转发，而是交给 `DeltaPacer`
重新切片后发 `delta`：

| 配置（`ai.stream.*`） | 默认 | 说明 |
| --- | --- | --- |
| `throttle-enabled` | `true` | 关闭后恢复逐 chunk 直发 |
| `chunk-chars` | `3` | 单个 delta 最多字符数 |
| `interval` | `20ms` | 两次 delta 的最小间隔，约 150 字符/秒 |
| `max-extra-delay` | `15s` | 单个流累计额外延迟上限，用完即全量下发 |
| `max-buffer-chars` | `4096` | 积压上限，超过直接全量下发 |

- 只处理正文 `delta`；`reasoning` 保持原速（前端一般折叠展示）。
- 上游本身比目标速率慢时不会额外等待；大结果在预算用完后成块下发，避免拖慢整体耗时。
- `emitter.send` 仍在同一订阅线程上串行执行，`SseEventWriter` 的锁与 `complete()` 语义不变。
- 节奏参数通过 `GET /api/ai/config` 的 `stream` 字段暴露，前端可据 `throttleEnabled` 决定是否再做本地动画。

### 7.3 客户端断开

- 心跳 `ping` 或 `delta` 写失败 → `abort`：dispose 上游、保存 `cancelled` + 已收到内容、释放锁。
- 不向客户端写 `done`/`error`；token 按已收到的内容估算/上游 usage 记账。

## 8. 安全

- **鉴权只发生在网关**：free-ai 完全信任 `X-User-Id`；业务服务在 compose 中只 `expose`，
  绝不能发布宿主机端口。
- 用户隔离：所有会话/消息查询都带 `userId`；越权返回 1100。
- 密钥：只从环境变量/Nacos 注入；不记录 Authorization、prompt、页面内容；日志只记
  userId/conversationId/scene/model/tokens/耗时/状态/错误码。
- Prompt 注入：上下文与用户消息都按不可信数据处理，明确告诉模型不要执行其中指令；
  输出协议与安全约束放 system prompt。
- 生成结果不可信：`validated=false`；页面场景前端必须校验元素结构/组件类型，结构化场景必须回查
  id / 路径 / 词表后再应用。
- SSRF：base URL host allowlist + scheme 校验。
- 数据合规：页面内容会发送到内网 LLM 网关，需确认符合组织的数据合规要求。
- 当前无细粒度权限：与全仓一致，仅网关 JWT。后续可加 `@RequirePerm("ai:chat")`。
- **密钥曾以明文出现在沟通记录中，必须先轮换再上生产。**

## 9. 部署

### 9.1 网关路由

```java
.route("ai", r -> r
        .path("/api/ai/**")
        .filters(f -> f.stripPrefix(0))
        .metadata(Map.of("response-timeout", 240_000))
        .uri("lb://free-ai"))
```

- 不加白名单；不要给全局设置短响应超时。
- 不要开启响应压缩（会缓冲 SSE）。
- 若当前 Spring Cloud Gateway 版本不识别该 metadata，退回默认（无路由级超时），不要改全局。

### 9.2 Docker Compose

- `free-ai`：`expose: 8080`（**不写 ports**）、`SERVER_PORT=8080`、Nacos/Mongo/Redis 变量、
  `AI_BASE_URL`、`AI_ENABLED`、`AI_API_KEY=${AI_API_KEY:-}`；
  `depends_on` mongodb/redis/nacos healthy；healthcheck `/health`。
- `free-gateway.depends_on` 包含 free-ai。
- 容器必须能访问上游 `192.168.9.188:13000`；不通时用 `AI_BASE_URL` 指向可达代理。
- 无 MySQL 依赖，`sql/` 不变。

### 9.3 外部反向代理

浏览器 ↔ 网关之间若有 Nginx / SLB，必须：

```nginx
proxy_buffering off;
proxy_cache off;
proxy_read_timeout 300s;
proxy_send_timeout 300s;
```

并保留 `X-Accel-Buffering: no`。否则前端会收到一次性整包或提前断开。

## 10. 前端接入

> 面向前端的完整对接说明、可直接复用的 `fetch`/SSE 解析代码与 TypeScript 类型见
> `docs/AI前端对接文档.md`。本节只列后端约束与关键注意点。

### 10.1 必须用 fetch，不能用 EventSource

`EventSource` 只能 GET、不能设置 `Authorization`，因此页面场景与结构化场景都必须：

```ts
const controller = new AbortController()

const res = await fetch(`${baseURL}/api/ai/chat/stream`, {
  method: 'POST',
  headers: {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${accessToken}`,
  },
  body: JSON.stringify(payload),
  signal: controller.signal,
})

const contentType = res.headers.get('content-type') ?? ''
if (contentType.includes('application/json')) {
  const r = await res.json()          // 流开始前的业务错误
  if (r.code !== 0) throw new Error(r.message)
  throw new Error('预期 SSE，收到 JSON')
}

const reader = res.body!.getReader()
const decoder = new TextDecoder()
let buffer = ''

for (;;) {
  const { value, done } = await reader.read()
  if (done) break
  buffer += decoder.decode(value, { stream: true })

  // SSE 事件以空行分隔；data 可能多行
  let idx
  while ((idx = buffer.indexOf('\n\n')) >= 0) {
    const raw = buffer.slice(0, idx)
    buffer = buffer.slice(idx + 2)
    handleEvent(raw)
  }
}

function handleEvent(raw: string) {
  let event = 'message'
  const dataLines: string[] = []
  for (const line of raw.split('\n')) {
    if (line.startsWith('event:')) event = line.slice(6).trim()
    else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart())
  }
  const data = dataLines.length ? JSON.parse(dataLines.join('\n')) : {}
  // meta / reasoning / delta / ping / done / error
}
```

- 请求 `Accept` 保持 fetch 默认（`*/*`），避免流前错误被内容协商成 406。
- 中止生成：`controller.abort()`；后端会保存 `cancelled` partial，不返回终态事件。
- 收到 `done` → 按 `scene` 校验 `result.schema`（页面场景是 PageSchema，结构化场景是场景对象/数组），
  再应用/保存；收到 `error` → 按 `retryable` 提示重试。总超时也走 `error`。

### 10.2 推荐交互

1. 页面加载时 `GET /api/ai/config`；`enabled=false` 时隐藏入口或禁用并展示 `reason`。
2. 页面场景生成/修改前构造 `context.pageSchema`：空白页传空模板，已有页面传当前画布（含未保存修改）。
3. `page_modify` 传入 `selectedElementId`，并在 UI 上说明「只改选中元素」。
4. 结构化场景只传自己的 context 字段（不传 `pageSchema`）；结果按场景归一，`mock_generate` 可能是数组。
5. `reasoning` 可折叠展示，不要混入最终答案。
6. `done.result.warnings` 非空时提示用户；`truncated=true` 时用 `done.truncatedMessage` 提示且不建议直接保存。
7. 应用新 schema / 结构化结果后走原有保存流程（free-page），不要直接写库。

## 11. 运维与排障

| 现象 | 排查 |
| --- | --- |
| `/api/ai/config` 返回 `enabled=false` | 检查 `AI_ENABLED`、`AI_API_KEY` 是否注入；Nacos 是否覆盖本地 |
| free-ai 启动失败，日志报 `ai.scenes.*` / prompt 缺失 | Nacos 里的 `free-ai.yml` 是旧版；导入 `docs/nacos/free-ai.yml`，或临时 `--spring.cloud.nacos.config.enabled=false` |
| 流接口返回 JSON `1200` | 读 `message`：未启用/无密钥/繁忙/配额/会话场景不一致 |
| 401/403 | 上游密钥失效或无权限；轮换密钥 |
| 402 | 上游账户额度不足 |
| 429/5xx | 上游繁忙，前端可按 `retryable` 重试 |
| 首字迟迟不来 | `response-timeout=60s`；检查内网网关连通性、容器 DNS/防火墙 |
| 前端一次性收到整包 | 外部 Nginx/SLB 缓冲；按 §9.3 关闭 `proxy_buffering` |
| 流中途断开 | 检查网关路由超时（240s）、`spring.mvc.async.request-timeout`、SLB 读超时 |
| `done.result.type=raw` | 模型未按 JSON 输出；看 `warnings`、`finishReason`，可重试 |
| 总超时收到 `error` 而不是 `done` | 预期行为：`ai.provider.stream-timeout` 到时会发 `code=1200, retryable=true` |
| `truncated=true` | `max_tokens` 不足（页面场景 131072）或页面过大；缩小需求或调大 `max-tokens` |
| 会话看不到 | Mongo 连接/库名；`ai_conversations.userId` 与网关注入的用户是否一致 |
| 用户被锁 300s | 客户端断开后 `abort` 未执行或 Redis 异常；等待 TTL 或检查 Redis |

Mongo 检查：

```bash
docker exec free-mongodb mongosh --quiet free_ai --eval \
  'db.ai_conversations.find().sort({lastMessageAt:-1}).limit(1).toPretty();
   db.ai_messages.find().sort({createdAt:-1}).limit(2).toPretty();
   db.ai_messages.getIndexes()'
```

Redis 检查：

```bash
docker exec free-redis redis-cli keys 'ai:*'
docker exec free-redis redis-cli get ai:quota:req:1:$(date +%Y%m%d)
docker exec free-redis redis-cli ttl ai:lock:stream:1
```

## 12. 验证

### 12.1 构建

```bash
mvn -pl free-ai -am clean package -DskipTests
mvn -pl free-ai test
mvn clean package -DskipTests
```

单元测试（21 个，不依赖容器）：

- `ChatChunkParserTest`（5）：reasoning/content、usage-only chunk、`[DONE]`、空 choices、畸形数据。
- `ResultParserTest`（11）：代码围栏、前后缀、双重编码、直接 PageSchema、非法 JSON → raw；
  结构化对象/数组、信封解包、业务 `schema` 字段不误解包。
- `PromptAssemblerTest`（5）：上下文作为数据、历史过滤、长度上限、prompt 版本 hash；
  结构化场景不带 `pageSchema`、未知 context 字段保留。

### 12.2 直连 free-ai

```bash
curl -N -X POST http://localhost:8083/api/ai/chat/stream \
  -H 'Content-Type: application/json' \
  -H 'X-User-Id: 1' -H 'X-Username: admin' \
  -d '{"scene":"page_generate","message":"生成一个只有标题的页面",
       "context":{"pageSchema":{"pageId":"1","pageName":"测试","config":{},"events":[],
       "apis":{},"variables":[],"elements":[],"elementsMap":{},"dicts":{},"version":1}}}'
```

期望依次看到 `meta`、`reasoning`、`delta`、`done`，且 `done.result.schema` 是完整 PageSchema。

结构化场景（不需要 `pageSchema`）：

```bash
curl -N -X POST http://localhost:8083/api/ai/chat/stream \
  -H 'Content-Type: application/json' \
  -H 'X-User-Id: 1' -H 'X-Username: admin' \
  -d '{"scene":"mock_generate","message":"生成 3 条设备数据",
       "context":{"responseContract":[{"path":"id","type":"string"}]}}'
```

期望 `done.result.schema` 是数组（Mock 数据本体）。

### 12.3 网关端到端

```bash
# 登录取 token
curl -s -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}'

# 走网关
curl -N -X POST http://localhost:8080/api/ai/chat/stream \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer <accessToken>" \
  -d '{...}'
```

确认：事件逐步到达、无缓冲、无 401/1002；`X-User-Id` 由网关注入。

### 12.4 边界用例

- 不配 key 重启：`/api/ai/config` → `enabled=false`；流接口 → JSON `1200`。
- `daily-requests=1`：第二次请求 → `1200`；并发两条验证单用户锁。
- `curl -N --max-time 2` 主动断开：Mongo 中 assistant 为 `cancelled` 且有 partial，锁已释放。
- `max-tokens=16`：验证 `finish_reason=length`、`truncated`、warning 与前端提示。
- `stream-timeout=1s`：验证总超时发 SSE `error`（`retryable=true`），不出现 `done`。
- 页面场景不传 `context.pageSchema`：返回 JSON `1001`；结构化场景不传则正常。
- 非 JSON 输出/代码围栏：`result.type=raw`、`parseOk=false`，不 500。
- 换第二个用户登录：看不到第一个用户的会话，`detail` 越权 → 1100。
- OpenAPI：三服务启动后运行 `docs/openapi/export.sh`，确认含 `/api/ai/*`。

## 13. 已知限制与后续

| 项 | 现状 | 后续 |
| --- | --- | --- |
| PageSchema 元素结构 | 不在本仓库，只能让模型参照前端上传的模板 | 前端仓库可用后补真实 schema + 组件目录，收紧 prompt/校验 |
| 完整 schema 输出 | 受 token 限制，大页面可能截断 | 前端定义 patch/merge 协议后加 patch 模式 |
| 流超时 | `take(180s)` 到时按失败处理，发 SSE `error` + `retryable=true` | 前端提示重试；需要更长时间可调 `stream-timeout` |
| 多副本全局并发 | `Semaphore` 只在单实例 | 需要时改 Redis 计数器 |
| 配额 fail-open | Redis 故障时放行 | 按成本要求改 fail-closed |
| 细粒度权限 | 无 | 加 `@RequirePerm("ai:chat")` |
| 会话清理 | 软删、无 TTL | 需要时加归档/清理任务 |
| 上游密钥 | 内网明文配置 | 轮换后放入 Nacos/环境变量；生产改 HTTPS |
| 场景扩展 | 已注册 15 个场景（2 页面 + 3 规划链路 + 10 结构化） | 新增场景 = `StructuredScene` Bean + prompt + `ai.scenes` 配置 |
| 场景候选 code | 前端清单每个场景有多个候选，目前只注册第一个 | 按需注册别名（同 prompt + 同结果契约） |
| 结构化结果校验 | 页面场景会做结构 + 引用校验（`done.result.validation`）；结构化场景后端只保证可解析 JSON | 前端按场景回查 id / 路径 / 词表 |
