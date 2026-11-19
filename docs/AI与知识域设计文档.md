# AI 与知识域设计文档（free-ai / free-knowledge）

> 2026-11-10 整理合并。本文合并自原 `AI大模型服务设计文档.md`、`知识文档上传与Confluence导入.md`、
> `知识语义注入与指标自动关联-设计与实现.md` 三份文档，正文未删减，按「AI 服务 → 知识文档来源 → 语义与指标」排列。
> 代码与本文冲突时以**代码**为准；改动方向以本文为参考。
>
> 结构：第一部分 free-ai（架构、API/SSE、场景、数据、配置、安全、部署）；
> 第二部分 知识文档上传与 Confluence（解析器 SPI、来源追踪、配置边界）；
> 第三部分 知识语义注入与指标自动关联（字典/契约/指标注入、待建指标候选）。
> 知识域检索/向量/页面索引的契约见 `SpringCloud后端服务设计文档.md` 与 `../CLAUDE.md`；前端契约见 `前端对接文档.md`。

## 第一部分：AI 大模型服务（free-ai）

> 适用范围：`free-ai` 微服务 v1（编辑器内页面生成/修改 + 先规划后生成 + 10 个结构化场景）。
> 代码与本文冲突时以代码为准；改动方向以本文为参考。

### 1. 背景与范围

#### 1.1 目标

给低代码编辑器提供「自然语言 → 结构化 JSON」能力：

- 用户在编辑器里描述页面，AI 流式返回一个**完整 PageSchema**，前端替换或合并到画布；
- 用户选中某个元素后提出修改要求，AI 返回修改后的完整 PageSchema；
- 编辑器各配置面板（接口、结构、Mock、契约、文案、动作、变量、字典、诊断、样式）通过
  **结构化场景**复用同一条 SSE 通道，各自返回场景对象/数组；
- 会话历史按用户持久化，可列表、回看、改名、删除；
- 长连接、密钥、配额与主业务隔离，不拖垮 free-page / free-system。

#### 1.2 v1 范围

| 做 | 不做（留口子） |
| --- | --- |
| `page_generate` 页面生成 / `page_modify` 页面修改 | 通用问答、组件级增量 patch |
| 10 个结构化场景（见 §4.1） | patch / diff 协议（页面场景仍只返回完整 schema） |
| SSE 流式输出 | 前端自定义 model / temperature / max_tokens |
| Mongo 持久化会话与消息 | 服务端渲染缓存、向量检索、RAG |
| 日配额 + 单用户并发生成上限（默认 3） | 细粒度权限点（当前与全仓一致，仅网关 JWT） |

#### 1.3 关键决策

| 决策 | 理由 |
| --- | --- |
| 新建独立微服务 `free-ai`（8083） | 长连接、上游密钥、配额与页面域隔离；故障不扩散 |
| 前端随请求上传当前 PageSchema | 能识别画布上未保存的修改；free-ai 不需要回调 free-page |
| 返回完整 PageSchema | 前端已有 schema 合并/替换逻辑；patch 协议待前端定义 |
| 不引入 Spring AI / 官方 SDK | 直接 WebClient 调用标准对话接口，换供应商成本低 |
| 会话存 MongoDB（库 `free_ai`） | 消息是半结构化长文本，不需要 MySQL 事务；不新增表 |
| 配额/流锁存 Redis | 多副本下天然共享；单机 `Semaphore` 只兜全局并发 |

### 2. 架构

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

#### 2.1 与其它服务的关系

- **不共享表**，不调用 free-system / free-page。
- 页面保存仍走 free-page；free-ai 只产出候选 schema。
- 网关对 `/api/ai/**` **不加白名单**，必须带 access token。
- free-ai 是普通 Servlet 服务，复用了 free-common 的 `R`、`GlobalExceptionHandler`、
  `UserContext`、`/health`；WebFlux 只用于 `WebClient`（显式 `spring.main.web-application-type: servlet`）。

#### 2.2 代码结构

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

### 3. API 契约

所有接口：

- 走网关 `http://localhost:8080`，路径含 `/api`；
- 统一信封 `R<T> = {code,data,message}`，**HTTP 状态码恒为 200**；
- 只用 GET / POST，路径不带参数；
- 用户身份只取网关注入的 `X-User-Id`（`UserContext`），**不接受请求体里的 userId**；
- 会话/消息只能被所属用户访问，越权一律 `1100 不存在`（不泄露存在性）。

#### 3.1 接口总表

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

#### 3.2 `GET /api/ai/config`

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

#### 3.3 `POST /api/ai/chat/stream`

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

#### 3.4 SSE 事件协议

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

##### 错误边界

| 阶段 | 返回形式 |
| --- | --- |
| 发出 `meta` 之前（参数/归属/配额/未配置/繁忙） | 普通 JSON `R`，`Content-Type: application/json` |
| 发出 `meta` 之后（上游失败） | SSE `error` 事件 |
| 达到总超时（`ai.provider.stream-timeout`，默认 180s） | 保存 `failed` + partial，SSE `error`（`code=1200`、`retryable=true`、`message=AI 生成超时…`） |
| 客户端主动断开 / emitter 超时 | 不写 `done`/`error`；保存 `cancelled` partial |

前端必须检查响应 `Content-Type`：`application/json` 按 `R` 处理，`text/event-stream` 才按事件流解析。

#### 3.5 会话接口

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

### 4. 场景与 Prompt

#### 4.1 场景抽象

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

#### 4.2 Prompt 组装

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

#### 4.3 结果解析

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

### 5. 数据模型

#### 5.1 MongoDB（库 `free_ai`）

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

#### 5.2 Redis

| Key | 内容 | TTL |
| --- | --- | --- |
| `ai:quota:req:{userId}:{yyyyMMdd}` | 当日请求数 | 次日 02:00 |
| `ai:quota:tok:{userId}:{yyyyMMdd}` | 当日 token 数（含 reasoning） | 次日 02:00 |
| `ai:lock:stream:{userId}` | ZSET：member=流 token，score=该流过期时间戳；并发位上限 `ai.limits.max-streams-per-user`（默认 3） | 120s（心跳续期，每个 member 各自过期） |

`acquire` 用一段 Lua 原子完成：清理过期流 → 查并发数 → 查请求/token 配额 → `ZADD` 占位 → `INCR` 请求数；
返回 `-2` 并发已满、`-1` 配额超限、`1` 成功。`release` 用 `ZREM` 只删自己的 member，天然幂等，
不会误删别的流。Token 在流结束/中断时 `INCRBY`（优先上游 usage，缺失时估算）。

> 并发超限**直接拒绝、不排队**：一条流可能持续数分钟，排队只会让用户干等。
> Agent 编排（`free-agent`）一次 run 只占一个生成流，因此在 `free-agent` 设了同样的
> `FREE_AGENT_MAX_CONCURRENT_RUNS_PER_USER=3`，让超限请求在 Agent 入口就被挡掉（429），
> 而不是等走到生成步骤才失败。

- Redis 异常默认 **fail-open**（记 WARN 后放行），`ai.limits.fail-open=false` 可改为 fail-closed。
- 单用户并发由 `ai.limits.max-streams-per-user`（默认 3）约束，跨副本共享（Redis ZSET）；
  全局并发用本地 fair `Semaphore(ai.limits.max-concurrent-streams)`，只约束单实例；多副本时总并发为副本数 × 50。
- `ai.enabled=false` 时不发起请求，也不占用配额。

### 6. 配置

#### 6.1 本地 `free-ai/src/main/resources/application.yml`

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
    # 单用户同时进行的生成流上限（= 同时能跑几个 Agent 任务），超限直接 1200 不排队
    max-streams-per-user: 3
    max-concurrent-streams: 50
    fail-open: true
    heartbeat-seconds: 15
  mongo:
    ensure-indexes: true
```

#### 6.2 Nacos 双份配置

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

#### 6.3 密钥与上游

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

### 7. SSE 生命周期与并发

#### 7.1 时序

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

#### 7.2 并发与一致性

- `StreamState.finalized` / `released` 用 CAS：`onCompletion`、`onTimeout`、上游错误、心跳失败
  可能同时触发，保证只落一次终态、只释放一次锁。
- `SseEventWriter` 对 `emitter.send` 加锁，并保证 `complete()` 只执行一次。
- 阻塞的 Mongo 写放在 `boundedElastic`，不在 Netty event loop 上执行。
- 单用户流锁 TTL 300s，客户端断开后由 `abort` 主动释放；进程崩溃时靠 TTL 兜底。
- 多副本：配额/流锁跨副本有效；全局 `Semaphore` 只在单实例内生效。

#### 7.3 输出节奏（DeltaPacer）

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

#### 7.3 客户端断开

- 心跳 `ping` 或 `delta` 写失败 → `abort`：dispose 上游、保存 `cancelled` + 已收到内容、释放锁。
- 不向客户端写 `done`/`error`；token 按已收到的内容估算/上游 usage 记账。

### 8. 安全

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

### 9. 部署

#### 9.1 网关路由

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

#### 9.2 Docker Compose

- `free-ai`：`expose: 8080`（**不写 ports**）、`SERVER_PORT=8080`、Nacos/Mongo/Redis 变量、
  `AI_BASE_URL`、`AI_ENABLED`、`AI_API_KEY=${AI_API_KEY:-}`；
  `depends_on` mongodb/redis/nacos healthy；healthcheck `/health`。
- `free-gateway.depends_on` 包含 free-ai。
- 容器必须能访问上游 `192.168.9.188:13000`；不通时用 `AI_BASE_URL` 指向可达代理。
- 无 MySQL 依赖，`sql/` 不变。

#### 9.3 外部反向代理

浏览器 ↔ 网关之间若有 Nginx / SLB，必须：

```nginx
proxy_buffering off;
proxy_cache off;
proxy_read_timeout 300s;
proxy_send_timeout 300s;
```

并保留 `X-Accel-Buffering: no`。否则前端会收到一次性整包或提前断开。

### 10. 前端接入

> 面向前端的完整对接说明、可直接复用的 `fetch`/SSE 解析代码与 TypeScript 类型见
> `前端对接文档.md` 第一部分。本节只列后端约束与关键注意点。

#### 10.1 必须用 fetch，不能用 EventSource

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

#### 10.2 推荐交互

1. 页面加载时 `GET /api/ai/config`；`enabled=false` 时隐藏入口或禁用并展示 `reason`。
2. 页面场景生成/修改前构造 `context.pageSchema`：空白页传空模板，已有页面传当前画布（含未保存修改）。
3. `page_modify` 传入 `selectedElementId`，并在 UI 上说明「只改选中元素」。
4. 结构化场景只传自己的 context 字段（不传 `pageSchema`）；结果按场景归一，`mock_generate` 可能是数组。
5. `reasoning` 可折叠展示，不要混入最终答案。
6. `done.result.warnings` 非空时提示用户；`truncated=true` 时用 `done.truncatedMessage` 提示且不建议直接保存。
7. 应用新 schema / 结构化结果后走原有保存流程（free-page），不要直接写库。

### 11. 运维与排障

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

### 12. 验证

#### 12.1 构建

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

#### 12.2 直连 free-ai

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

#### 12.3 网关端到端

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

#### 12.4 边界用例

- 不配 key 重启：`/api/ai/config` → `enabled=false`；流接口 → JSON `1200`。
- `daily-requests=1`：第二次请求 → `1200`；并发两条验证单用户锁。
- `curl -N --max-time 2` 主动断开：Mongo 中 assistant 为 `cancelled` 且有 partial，锁已释放。
- `max-tokens=16`：验证 `finish_reason=length`、`truncated`、warning 与前端提示。
- `stream-timeout=1s`：验证总超时发 SSE `error`（`retryable=true`），不出现 `done`。
- 页面场景不传 `context.pageSchema`：返回 JSON `1001`；结构化场景不传则正常。
- 非 JSON 输出/代码围栏：`result.type=raw`、`parseOk=false`，不 500。
- 换第二个用户登录：看不到第一个用户的会话，`detail` 越权 → 1100。
- OpenAPI：三服务启动后运行 `docs/openapi/export.sh`，确认含 `/api/ai/*`。

### 13. 已知限制与后续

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

## 第二部分：知识文档上传与 Confluence 导入（P2 后端）

### 1. 目标与链路

free-knowledge 原先只接受 `POST /api/knowledge/documents/import` 的 JSON `contentMd`（人工先转 Markdown）。
P2 增加「各种来源 → 规范 Markdown」的解析层，再复用原有入库链路：

```
multipart 文件 / Confluence Storage XHTML
        │
        ▼
DocumentTypeDetector（扩展名 + magic bytes + 来源）
        ▼
DocumentParser（markdown | text | pdf | docx | confluence）→ 规范 Markdown
        ▼
DocumentService.importMarkdown
  ├─ MarkdownParser → MarkdownChunker（切块）
  ├─ ContentHash（markdown + parserVersion + 切块参数）→ 幂等判定
  ├─ rq_document / rq_document_version / rq_chunk
  └─ Mongo rq_doc_contents（format=markdown，sourceFormat=parserId）
```

**只保存转换后的 Markdown**，不保存原始文件（不落 MySQL / Mongo / MinIO / 磁盘）。
切块仍以 `embedding_status=none` 入库，后续由 `EmbeddingAutoTask` 或手动 `embedding/rebuild` 补齐向量。

### 2. 接口

统一 `POST`、`R<T>`、HTTP 200，业务成败看 `code`。上传接口是 multipart，其余是 JSON。

#### 2.1 文件上传

`POST /api/knowledge/documents/upload`
`Content-Type: multipart/form-data`

| part | 必填 | 说明 |
| --- | --- | --- |
| `file` | 是 | `.md` / `.markdown` / `.txt` / `.pdf` / `.docx` |
| `documentId` | 否 | 追加版本到已有文档 |
| `title` | 否 | 缺省顺序见下；**追加版本时优先保留原标题** |
| `moduleId` / `docType` / `sensitivity` | 否 | 同 `documents/import` 语义；追加时**不传即保留原值** |
| `tags` | 否 | 重复 part 或逗号分隔（`,` / `，`）；不传时新建为 `[]`、追加保留原标签 |

`title` 缺省顺序：

1. 显式传入的 `title`；
2. **传了 `documentId` 时：已有文档标题**（只更新内容不应意外改标题）；
3. 解析器标题线索（PDF 大标题 / DOCX 标题样式 / Markdown 一级标题）；
4. 文件名去扩展名；
5. `未命名文档`。

传 `documentId` 时，`moduleId` / `docType` / `sensitivity` / `tags` 未传一律保留原值
（`moduleId` 的「不传 = 全局」只适用于新建文档）。

响应 `R<ImportResultVO>`，新增字段：

| 字段 | 说明 |
| --- | --- |
| `sourceType` | `upload` |
| `sourceRef` | 原始文件名（净化后，最长 255） |
| `sourceSpace` | 上传为 `null`；Confluence 为 spaceKey |
| `sourceVersion` | 文件 SHA-256 前 16 位 |
| `unchanged` | 内容 hash 未变时为 `true`，不创建新版本 |

```bash
curl -s -X POST 'http://localhost:8084/api/knowledge/documents/upload' \
  -H 'X-User-Id: 1' -H 'X-Username: tester' \
  -F 'file=@D:/tmp/需求.pdf;type=application/pdf' \
  -F 'title=需求文档' -F 'moduleId=100' -F 'docType=requirement' \
  -F 'tags=需求' -F 'tags=指标'
```

`unchanged=true` 只在**传了 `documentId`** 且转换后的 Markdown 与已有版本 `contentHash` 一致时出现：
不建版本、不重新切块、不记 `ingest` 任务，只更新来源追踪（标题仅在显式传 `title` 时才改）；
不传 `documentId` 时永远新建文档。
归档（`archived`）文档在再次成功导入正文（新建版本或命中 `unchanged`）时会自动恢复为 `active`。

#### 2.2 Confluence 单页导入

`POST /api/knowledge/documents/confluence/import`

```json
{
  "pageUrl": "https://confluence.example.com/pages/123456/Requirement",
  "pageId": null,
  "moduleId": 100,
  "docType": "requirement",
  "tags": ["需求"],
  "sensitivity": "internal"
}
```

- `pageUrl` / `pageId` 二选一；`pageId` 必须是纯数字。
- 实际请求永远打到配置的 `knowledge.confluence.base-url`，`pageUrl` 只用于提取 pageId。
- 按 `source_type=confluence + source_ref=pageId` 定位已有文档并追加版本；标题取页面标题。
- 相同内容重复导入返回 `unchanged=true`；页面版本未变时空间同步会直接跳过正文拉取。
- Confluence 未启用 / 未配置 base-url、token、host-allowlist → **1201**；
  上游 401/403/404、超时、页面无正文、响应解析失败 → **1202**；
  `pageUrl` 不合法 / host 不在白名单 / 无法提取 pageId → 1001。
- 非 Confluence 链接会被**先行识别**并返回 1001（即使 Confluence 未配置）：
  语雀 `yuque.com`、飞书 `feishu.cn` / `larksuite.com`、Notion `notion.so` / `notion.site`、
  腾讯文档 `docs.qq.com`、石墨 `shimo.im`、金山 `kdocs.cn`、WPS `wps.cn`。
  message 明确指出平台，并引导导出 Markdown / Word / PDF 后走 `documents/upload`。
- 其余 1001 文案也带具体原因：host 不在白名单时列出实际域名与允许域名；
  提取不到 pageId 时给出支持的链接格式；`pageId` 非数字时给出当前值（截断到 64 字符）。

#### 2.3 Confluence 空间同步

`POST /api/knowledge/documents/confluence/sync`

```json
{
  "spaceKey": "ENG",
  "label": null,
  "limit": 50,
  "start": 0,
  "moduleId": 100,
  "docType": "requirement",
  "tags": ["需求"],
  "sensitivity": "internal",
  "failFast": false,
  "archiveMissing": false
}
```

- `limit` 缺省 50，上限 `knowledge.confluence.max-pages-per-sync`（默认 200）；超上限返回 1001，不静默截断。
- `start` 是空间列表的**起始偏移**（0 起，默认 0）。`limit` 是「从 start 起最多扫描多少页」。
  空间大于一次 `limit` 时，响应 `truncated=true` 并给出 `nextStart`；下一次同步把它原样传回即可续扫。
  不带 `start` 的请求行为与之前一致（从 0 开始）。
- 列表按 `spaceKey + type=page + status=current` 分页；`label` 可选。
- 单页失败默认记入 `errors`（最多 50 条，`errorsTruncated=true`）并继续；`failFast=true` 立即中断，
  异常 message 带已处理页数（新建 / 更新 / 未变 / 失败）。
- 同一 `spaceKey` 同一时间只允许一轮同步：Redis 租约 `knowledge:confluence:sync:{spaceKey}`，
  默认 TTL 30 分钟（`knowledge.confluence.sync-lock-ttl`），正常结束主动释放；
  并发请求返回 **1103**「该空间已有同步任务正在执行」。Redis 异常时 fail-open（不阻塞同步）。
- `archiveMissing=true` 时，只有「完整同步」（`start=0`、无 label、未截断、无失败）才把该 space 下
  本次未出现的 Confluence 文档置为 `archived`（只改元数据，不删版本/切块）。默认 false。
  带 `start` 的续扫不会归档。
- 已归档的 Confluence 文档如果再次被同步到（新建版本或内容未变），会自动恢复为 `active`，
  并相应计入 `updated` / `unchanged`。

响应 `ConfluenceSyncResultVO`：

| 字段 | 说明 |
| --- | --- |
| `spaceKey` / `scanned` | 空间与本次扫描页数 |
| `created` / `updated` / `unchanged` / `failed` | 分类计数 |
| `archived` | 本次归档数 |
| `truncated` | 列表还有下一页（达到 limit） |
| `nextStart` | 续扫游标；`truncated=true` 时传给下一次的 `start`，否则为 null |
| `errors` / `errorsTruncated` | 失败明细（pageId: 原因，已脱敏） |
| `jobId` / `costMs` | 汇总任务与耗时 |

`code=0` 只代表列表拉取成功，可能有单页失败（看 `failed` / `errors`）；
列表拉取失败或 `failFast` 中断返回非 0（1202 / 1200），且已处理页面已各自提交、不会回滚。

> 空间同步整体记一条 `rq_job(jobType=confluence_sync)`；逐页默认不记 `ingest` 任务
> （`record-page-jobs=false`）。上传与单页导入仍记 `ingest`。

#### 2.4 Confluence 可用性探测

`GET /api/knowledge/documents/confluence/status`

只读返回配置状态，**不发起上游请求**，也不返回 token：

```json
{
  "enabled": true,
  "configured": true,
  "reason": null,
  "baseUrlHost": "confluence.example.com",
  "allowedHosts": ["confluence.example.com"]
}
```

`configured=false` 时 `reason` 给出中文原因（未启用 / 未配置 base-url / 未配置 token /
base-url 配置不合法 / 未配置 host-allowlist / host 不在白名单），前端据此禁用入口并展示原因，
不要引导用户重试。

### 3. 解析规则与限制

| 解析器 | parserId | parserVersion | 说明 |
| --- | --- | --- | --- |
| Markdown | `markdown` | `md-v1` | 原样直通，仅统一换行；与 JSON import 共用 parserVersion |
| 纯文本 | `text` | `text-v1` | 空行分段，行首 `#` / `>` / 列表 / 代码围栏等转义 |
| PDF | `pdf` | `pdf-v1` | PDFBox 3，按字号推断标题、删除页眉页脚与页码 |
| DOCX | `docx` | `docx-v1` | POI XWPF，标题样式/大纲级别、GFM 表格、粗斜体、链接、图片占位 |
| Confluence | `confluence` | `confluence-v1` | Storage XHTML → Markdown（jsoup，不加载外部资源） |
| PDF（扫描件） | `pdf-ocr` | `ocr-v1-<hash8>` | 文本层为空时逐页渲染（默认 DPI 200）后调用 free-ocr |
| 图片 | `image-ocr` | `ocr-v1-<hash8>` | png / jpg / jpeg / bmp / tiff，单图单页 |

`parserVersion` 参与 `ContentHash`：解析规则或库版本变化会改变输出时必须 bump，否则幂等判定会失真。
OCR 两个解析器的版本由「引擎 + 引擎版本 + 模型 + DPI + 语言 + 是否页标记」派生
（`ocr-v1-` + 8 位 hash，共 15 字符，受 `parser_version` 的 32 字符限制），
换引擎或改渲染参数会自动产生新版本，旧版本内容仍可读。

同一格式可以有多个解析器：注册表按 `order()` 依次尝试，**只有 1200（格式合法但无正文）才回退**。
PDF 因此是「文本层（order 0）→ 扫描件 OCR（order 10）」；1001（加密/超限）、1203（OCR 未配置）、
1204（OCR 上游失败）一律原样抛出，避免把「加密 PDF」当成「扫描件」重试一遍。

判定规则：

- 扩展名优先，magic bytes 交叉校验；浏览器上报的 Content-Type 只作为无扩展名时的线索。
- `.doc` 直接返回 1001：「不支持旧版 .doc 文件，请另存为 .docx 后重试」。
- PDF 前 1024 字节必须含 `%PDF-`；DOCX 必须是 ZIP 且含 `[Content_Types].xml` 与 `word/document.xml`；
  文本拒绝 NUL 与高比例控制字符（UTF-16 BOM 除外）。
- 图片必须扩展名与魔数一致（png `89 50 4E 47` / jpeg `FF D8 FF` / bmp `42 4D` / tiff `49 49 2A 00` 或 `4D 4D 00 2A`）；
  伪造扩展名返回 1001。
- 编码：UTF-8（去 BOM）→ UTF-16 BOM → GB18030 回退。

已知限制：

- PDF（文本层）：表格按文本流提取、多栏可能交错；缺少 ToUnicode 的 CJK PDF 可能乱码。
- PDF（扫描件）与图片：依赖每页渲染质量；不做版式还原、不保证表格结构、不做图表/流程图语义理解；
  手写体与低分辨率扫描件效果差。整篇逐页 OCR，**不做「只补空白页」的逐页混合**（留到 P3）。
- DOCX：只支持 `.docx`；合并单元格、有序列表编号、修订痕迹、文本框/页眉页脚做近似或忽略。
- Confluence：不做子页面/附件递归；未知宏有 rich-text-body 就渲染，否则丢弃并记 warning。

### 3.1 OCR（扫描件 / 图片）

识别在**独立的 Python 服务 `free-ocr`**（`free-code-python` 仓的 `services/ocr`，默认 8086）里完成；
free-knowledge 只做「页图渲染 + 调用 + 编排」，不内嵌 OCR 原生库，也不把 PDF 甩给上游。

```text
上传 → DocumentTypeDetector（IMAGE / PDF）
     → DocumentParserRegistry（同格式有序链）
        ├ PDF: PdfDocumentParser（文本层）──1200──▶ PdfOcrDocumentParser
        └ IMAGE: ImageOcrDocumentParser
     → OcrService（Java）
        ├ 像素/字节上限校验（渲染前，防 OOM）
        ├ 并发信号量（knowledge.ocr.max-concurrency）
        └ HttpOcrEngine ──HTTP──▶ free-ocr
     → 规范 Markdown → DocumentService.importMarkdown（切块/哈希/入库/向量化完全复用）
```

- **文本层优先**：数字 PDF 由 `pdf` 解析器直接返回，零 OCR 成本；只有它报 1200 才回退到 `pdf-ocr`。
- **控制面/数据面分离**：文档、版本、权限、任务、审计全部在 Java；`free-ocr` 无状态，
  只接收单张图片字节，返回 `text / lines[] / confidence`，不落盘、不连库、不感知用户。
- **可降级**：`knowledge.ocr.enabled=false` 或未配 base-url 时，扫描件与图片返回 1203，
  其它格式行为与之前完全一致；OCR 服务挂掉只影响扫描件，不影响数字文档。

`free-ocr` 契约（Java 侧只依赖这些字段）：

```jsonc
// POST /ocr  {image(base64), format: png|jpeg|bmp|tiff, lang, return_bbox}
// 200
{"engine":"rapidocr","engineVersion":"1.4.0","model":"pp-ocrv4",
 "text":"第一行\n第二行","confidence":0.93,      // 0–1
 "lines":[{"text":"第一行","confidence":0.95,"box":[x1,y1,x2,y2]}],  // 整数像素、左上原点、轴对齐
 "blocks":[],"durationMs":812}
// GET /health  → 200 ok / 503 warming|error（含 warmed 与 detail）
// GET /version → {engine, engineVersion, model, version}
```

配置（`application.yml` 与 `docs/nacos/free-knowledge.yml` 各一份，Nacos 覆盖本地）：

| 配置 | 环境变量 | 默认 | 说明 |
| --- | --- | --- | --- |
| `knowledge.ocr.enabled` | `KNOWLEDGE_OCR_ENABLED` | `false` | 总开关 |
| `knowledge.ocr.base-url` | `KNOWLEDGE_OCR_BASE_URL` | 空 | compose 内 `http://free-ocr:8086`，IDE `http://localhost:8086` |
| `knowledge.ocr.api-key` | `KNOWLEDGE_OCR_API_KEY` | 空 | 非空时以 `X-Internal-Token` 发送，需与 free-ocr 一致 |
| `knowledge.ocr.max-pages` | `KNOWLEDGE_OCR_MAX_PAGES` | 50 | 单文档页数上限 |
| `knowledge.ocr.max-sync-pages` | `KNOWLEDGE_OCR_MAX_SYNC_PAGES` | 50 | 同步上限；异步任务上线后下调到 5 |
| `knowledge.ocr.dpi` | `KNOWLEDGE_OCR_DPI` | 200 | PDF 渲染 DPI |
| `knowledge.ocr.max-pixels-per-page` | `KNOWLEDGE_OCR_MAX_PIXELS` | 40000000 | 单页像素上限 |
| `knowledge.ocr.max-concurrency` | `KNOWLEDGE_OCR_MAX_CONCURRENCY` | 2 | 同时识别数 |
| `knowledge.ocr.min-confidence` | `KNOWLEDGE_OCR_MIN_CONFIDENCE` | 0.6 | 低置信度只记 warning，不阻断入库 |
| `knowledge.ocr.page-markers` | `KNOWLEDGE_OCR_PAGE_MARKERS` | `false` | P2 与 chunk 页范围一起打开 |

错误码（与 Confluence 的 1201/1202 同构）：

| 码 | 场景 | 前端动作 |
| --- | --- | --- |
| 1203 | OCR 未启用 / 未配 base-url / 引擎未就绪 | 置灰图片与扫描件入口，不引导重试 |
| 1204 | 超时、429、5xx、响应解析失败 | 可重试；提示稍后再试 |
| 1200 | OCR 成功但没有正文（空白页 / 扫描质量过低） | 提示更换清晰度或改可复制文本的格式 |
| 1001 | 格式/魔数不符、超过文件/页数/像素上限、加密 PDF | 按消息提示 |

尚未做（P2/P3）：逐页混合（只 OCR 空白页）、表格结构识别、云 OCR / VLM 适配器、按 sensitivity 隔离的 OCR 缓存。

### 3.2 OCR 异步链路与原页溯源（P2 已落地）

同步链路上限受网关/容器超时约束，大扫描件走异步：

```text
POST /documents/upload（>5 页 或 async=true）
  ├ 存原件 → Mongo GridFS bucket rq_doc_originals
  ├ createStaging：rq_document(status=draft, current_version=0)
  ├ 入队 rq_task(task_type=document_ocr)
  └ 立刻返回 {documentId, version=0, ocrPending=true, taskId}

TaskWorker 领取
  └ DocumentOcrTaskHandler
     ├ 读原件（GridFS）
     ├ OcrService.recognizePdf / recognizeImage（逐页回调进度 ocr:3/8）
     ├ 拼 Markdown（page-markers=true 时插 `<!-- page:N -->`）
     ├ DocumentService.importMarkdown（追加版本，复用全部入库逻辑）
     └ attachOcrMeta：写 page_count / original_ref / original_size / original_sha256
        并把 draft 文档转 active
```

关键设计：

- **不另造入库链路**：异步只是「正文稍后到」，走的仍是 `importMarkdown`，切块 / hash / 指标关联 / 向量化全部复用。
- **幂等**：任务重试时 `importMarkdown` 按 contentHash 命中已有版本返回 `unchanged=true`，不会重复建版本。
- **同步上限只约束同步路径**：`max-sync-pages`（默认 5）由 `PdfOcrDocumentParser` 检查；
  `OcrService.recognizePdf` 只检查 `max-pages`（默认 50）。异步任务不受 `max-sync-pages` 限制。
- **页标记 → 切块页范围**：`<!-- page:N -->` 由 `MarkdownParser` 按行切段解析（不依赖 commonmark 对 HTML 块的处理），
  给 `DocumentBlock.pageNo` 赋值；`MarkdownChunker` 在跨页处**先 flush**，保证每个切块的 `page_start/page_end` 精确到页。
  页标记由 `knowledge.ocr.page-markers` 控制，默认关闭（关掉时页码为空，行为与之前一致）。
- **原件生命周期**：删除文档时一并删除 GridFS 原件（fail-open，删不掉只告警）；
  `knowledge.ocr.original-retention-days` 预留给按天清理孤儿原件。
- **原页预览**：`GET /documents/original?id=&version=&page=` 用同一套 DPI / 像素上限渲染，
  保证「用户看到的图」和「OCR 看到的图」是同一张。

数据变更（`sql/V20`、`sql/V21`，均已同步进 `V8` 建表，避免字典序导致全新卷缺列）：

| 表 | 新增 |
| --- | --- |
| `rq_document_version` | `page_count`、`original_ref`、`original_size`、`original_sha256` |
| `rq_chunk` | `page_start`、`page_end`、`idx_doc_page(document_id, version, page_start)` |

前端契约：`ImportResultVO` 增 `taskId/ocrPending/pageCount`；`DocumentVersionVO` 增 `pageCount/hasOriginal`；
`ChunkVO` 增 `pageStart/pageEnd`；`CitationVO` 增 `pageNo`。

仍未做：`reindex?reocr=true`（换引擎后从原件重识别）、按页取消（取消目前只在任务开始前生效）。


### 4. 数据与迁移

`rq_document` 新增：

| 列 | 说明 |
| --- | --- |
| `source_ref` | upload=文件名 / confluence=pageId |
| `source_space` | confluence=spaceKey |
| `source_version` | confluence=页面版本号 / upload=文件 sha256 前 16 位 |
| `idx_source (source_type, source_ref)` | 来源定位 |
| `idx_source_space (source_type, source_space)` | 空间同步/归档 |

- `sql/V8__init_knowledge.sql` 已包含上述列与索引（全新数据卷）。
- 已有数据卷手工执行：`docker exec -i free-mysql mysql -uroot -proot < sql/V12__document_source.sql`。
- 初始化脚本按文件名字典序执行，`V10` / `V11` / `V12` 都**先于** `V1__*`（字符 `0`/`1`/`2` < `_`）。
  V12 会先建库并用 `information_schema` 判断表/列/索引是否存在，可重复执行；V10/V11 同理。
  它们的效果已写进 `V1__init_page.sql` / `V1__init_system.sql`，因此全新数据卷不依赖早期 V1x 脚本。
  该顺序已用空数据卷 MySQL 容器实测通过。
- 不建 `(source_type, source_ref)` 唯一索引：上传文件名允许重复；Confluence 并发重复由服务层
  `findSource` 兜底。

Mongo `rq_doc_contents` 新增 `sourceFormat`（markdown/text/pdf/docx/confluence），`format` 仍为 `markdown`；
旧文档该字段为 null。`documents/detail`、`documents/list`、`import`/`upload` 响应均带来源字段。

### 5. 配置

两处 yml 必须同时改：`free-knowledge/src/main/resources/application.yml` 与
`docs/nacos/free-knowledge.yml`。

```yaml
spring:
  servlet:
    multipart:
      enabled: true
      max-file-size: ${KNOWLEDGE_UPLOAD_MAX_FILE_SIZE:50MB}
      max-request-size: ${KNOWLEDGE_UPLOAD_MAX_REQUEST_SIZE:55MB}
      file-size-threshold: 1MB

knowledge:
  upload:
    max-file-bytes: ${KNOWLEDGE_UPLOAD_MAX_BYTES:52428800}
    max-pdf-pages: ${KNOWLEDGE_UPLOAD_MAX_PDF_PAGES:500}
    allowed-extensions: md,markdown,txt,pdf,docx
  confluence:
    enabled: ${KNOWLEDGE_CONFLUENCE_ENABLED:false}
    base-url: ${KNOWLEDGE_CONFLUENCE_BASE_URL:}
    token: ${KNOWLEDGE_CONFLUENCE_TOKEN:}
    username: ${KNOWLEDGE_CONFLUENCE_USERNAME:}
    host-allowlist: ${KNOWLEDGE_CONFLUENCE_HOST_ALLOWLIST:}
    connect-timeout: ${KNOWLEDGE_CONFLUENCE_CONNECT_TIMEOUT:3s}
    read-timeout: ${KNOWLEDGE_CONFLUENCE_READ_TIMEOUT:15s}
    page-size: ${KNOWLEDGE_CONFLUENCE_PAGE_SIZE:50}
    max-pages-per-sync: ${KNOWLEDGE_CONFLUENCE_MAX_PAGES:200}
    max-page-chars: ${KNOWLEDGE_CONFLUENCE_MAX_PAGE_CHARS:5000000}
    fail-fast: ${KNOWLEDGE_CONFLUENCE_FAIL_FAST:false}
    record-page-jobs: ${KNOWLEDGE_CONFLUENCE_RECORD_PAGE_JOBS:false}
    sync-lock-ttl: ${KNOWLEDGE_CONFLUENCE_SYNC_LOCK_TTL:30m}
```

网关（`free-gateway/src/main/resources/application.yml` 与 `docs/nacos/free-gateway.yml`）：

```yaml
spring:
  codec:
    max-in-memory-size: ${GATEWAY_CODEC_MAX_IN_MEMORY_SIZE:60MB}
```

Spring Cloud Gateway 默认 256KB 内存缓冲，不放大时 50MB 上传会在网关层直接失败。
前置 Nginx/SLB 还需 `client_max_body_size 55m`，并放大 Confluence 同步接口的读超时。

### 6. 安全边界

- Confluence `base-url` / `token` / `username` **只从环境变量或 Nacos 注入**，不接受请求传入，
  不写日志、不进入错误文案。
- `host-allowlist` 启用时必填且必须包含 base-url 的 host；`pageUrl` 的 host 必须命中白名单；
  `pageId` 必须纯数字；`_links.next` 必须同源、端口一致、路径以 `/rest/api/content` 开头；3xx 不跟随。
- 上传文件不落盘、不执行、不解析外部实体；DOCX 解析设置 zip bomb 防护阈值。
- 网关与业务服务的边界不变：业务服务仍只 `expose`，不发布宿主机端口。

### 7. 错误码

| 场景 | code |
| --- | --- |
| 缺文件 / 空文件 / 超限 / `.doc` / 扩展名与内容不符 / 加密 PDF / 损坏 DOCX / 无法解码 / `pageId` 非数字 / `pageUrl` 不合法 / host 不在白名单 / `limit` 超上限 | 1001 |
| 正文为空（扫描件、空文档）；`failFast` 中断 | 1200 |
| Confluence 未启用 / 未配置 base-url、token、host-allowlist / base-url host 不在白名单 | 1201 |
| Confluence 上游失败：401/403/404、超时、页面无正文、响应解析失败、列表拉取失败、分页链接不合法 | 1202 |
| `documentId` 不存在 | 1100 |
| 同一 spaceKey 已有同步任务在执行 | 1103 |

**前端分流建议**：1001 校验请求参数不要原样重试；1201 是配置问题（禁用入口，不提示重试）；
1202 可提示「稍后重试」并保留已处理进度；1103 提示「该空间正在同步，请稍后」并禁用按钮；
1200 的 `failFast` 中断可展示 message（含已处理页数）后决定是否续扫。

⚠️ `code=0` 不代表全部页面成功：空间同步可能有 `failed > 0`，前端必须同时检查 `errors`。

### 8. 验证清单

1. 上传 md / pdf / docx → `documents/detail` 检查 `parserVersion`、来源字段、切块预览；
   `ImportResultVO` 含 `sourceType/sourceRef/sourceSpace/sourceVersion/unchanged`。
2. 重复上传同一文件（带 `documentId`）→ `unchanged=true`，版本号不变；不传 `documentId` 时新建标题
   优先取已有文档标题（追加场景）。
3. 等自动向量化一轮（默认 5 分钟）或手动 `embedding/rebuild` → `search?mode=hybrid` 有命中。
4. Mongo `rq_doc_contents`：`format=markdown`、`sourceFormat` 正确、`rawText` 为 Markdown，无二进制字段。
5. MySQL 检查 `source_type/source_ref/source_space/source_version` 与 `idx_source`。
6. `jobs/list`：上传/单页为 `ingest`；空间同步一条 `confluence_sync`（默认无逐页 ingest）。
7. 空 MySQL 数据卷起 compose，确认 V12 在 V8 之前执行不报错，最终三列两索引存在。
8. 失败场景：`.doc`、改名伪装、超限（不能是 5000）、加密 PDF、无文本层 PDF、损坏 DOCX、
   Confluence 未配置（1201）/ 白名单拒绝（1001）/ 302 / 404（1202）、单页失败不影响整批。
9. `GET documents/confluence/status`：未配置时 `configured=false` 且有 `reason`，不返回 token。
10. 游标续扫：空间页数 > `limit` 时 `truncated=true` 且 `nextStart` 有值；把 `nextStart` 作为 `start`
    再调一次，`scanned` 与首次不重叠，且不会触发归档。
11. 并发：同一 `spaceKey` 并行两次同步，第二次返回 1103；Redis 不可用时仍能执行（fail-open）。
12. 归档复活：把某篇 Confluence 文档手工置 `archived`，再同步该页 → 状态回到 `active`。
13. `documents/list` 传 `sourceType=confluence` 只返回该来源；传非法值返回 1001；不传返回全部。

## 第三部分：知识语义注入与指标自动关联（P2 后端）

> 状态：**已实现**（2026-11-09，`master`）
> 关联问题：AI 生成只用了组件目录，字典项 / 接口契约 / 指标定义没有进入上下文；指标靠手工录入；
> 文档导入后不会自动和指标建立关联。
>
> 本文写清「改了什么、为什么这么改、边界在哪、还没做什么」。4.2 解决「已有指标的关联」，
> 4.6 解决「新指标的发现」。

### 1. 背景

改造前的实际状态：

| 能力 | 是否进入生成 | 说明 |
| --- | --- | --- |
| 组件目录 | ✅ | 唯一完整的语义来源 |
| 字典 | ⚠️ 只有 `dictType` | 模型不知道有哪些选项 |
| 数据源 / 接口 | ⚠️ 只有 `code` | 模型不知道请求参数与响应字段 |
| 指标 | ❌ | `free-ai` 全仓无任何引用 |
| 页面索引 | ❌ | 建了、能看，但不进检索、不进规划 |

结论：**组件正确性已闭环，业务语义没有闭环**。

### 2. 总览

```
             ┌──────────────── Plan 阶段 ────────────────┐
需求 message → 知识检索 / 组件目录 / 资源 code / 指标定义 → Plan{sections,risks,openQuestions,citations}
             └──────────────────────────────────────────┘
                                   │ 人工确认 / 补充
                                   ▼
             ┌──────────── Generate 阶段 ───────────────┐
Plan + pageSchema → 按 Plan 引用解析：
                     字典项（dicts/list）
                     数据源契约（dataSources/detail，裁剪）
                     指标定义（internal/metrics/resolve）
                  → prompt → 生成 → 校验 → 修复 → done
             └──────────────────────────────────────────┘

文档导入 → 切块 → 指标自动发现（code 0.9 / name 0.8）
        → rq_doc_metric_link(status=suggested) → 人工 confirm / reject
```

### 3. A：业务语义注入

#### 3.1 注入内容与来源

| 片段 | 来源 | 注入阶段 | 上限（默认） |
| --- | --- | --- | --- |
| 字典项 `dicts[{dictType, items[{label,value}]}]` | free-page `POST /api/dicts/list`（按 `dictType` 精确过滤） | Generate | 20 个类型 / 每类 50 项 / 8KB |
| 数据源契约 `dataSources[{code, contract}]` | free-page `GET /api/dataSources/detail?id=` | Generate | 10 个 / 单个 4KB / 合计 20KB |
| 指标 `metrics[{code,name,unit,definition,calcMode,granularity,dimensions,dataSourceCodes}]` | free-knowledge `POST /internal/knowledge/metrics/resolve` | Plan + Generate | 10 个 / 8KB |

> `calcMode` / `granularity` 目前只是提示（取数方式、统计周期），用于 AI 选图表与聚合口径；
> 值服务（P2-5）上线前不取数、不执行公式。详见 `前端对接文档.md` 第四部分 §5.1。

> 页面 schema 本身、组件目录、知识引用保持原有逻辑不变。

#### 3.2 为什么是「按需」而不是「全量」

整库注入不可行：一个数据源契约几 KB，20 个字典几百个选项，会挤掉页面 schema 本身。
因此用 `PlanCodeExtractor` 从 **Plan JSON** 中递归提取被引用的编码：

- 字段名：`dictType(s)`、`dataSourceCode(s)`、`metricCode(s)`；
- 值可以是字符串或字符串数组，大小写不敏感、去重、保持出现顺序；
- 每类最多提取 20 个，单个编码截断到 100 字符。

只有 Plan 真正提到过的资源才会被拉取。**Plan 是「意图」，注入是「按意图取证」。**

#### 3.3 两个阶段的差异

**Plan 阶段**（`PagePlanService`）：

- 组件目录、资源 code、知识引用、**指标定义**（按检索词匹配，最多 10 条）；
- 指标只给「定义 / 单位 / 粒度 / 绑定数据源 code」，不给契约（体积大）；
- 目的：让规划里的指标口径、单位、维度是对的。

**Generate 阶段**（`AiChatService` + `SemanticContextEnricher`）：

- 从已确认 Plan 中提取 code；
- 字典项 + 数据源契约 + 指标定义，写入 `context.extra`，随后由 `BasePageScene` 序列化进 prompt；
- 目的：让生成的字段名、枚举值、请求参数与真实资源一致。

#### 3.4 预算与裁剪

配置在 `ai.semantics.*`（本地 `application.yml` 与 `docs/nacos/free-ai.yml` 两处都要改）：

| 配置 | 默认 | 作用 |
| --- | --- | --- |
| `enabled` | true | 总开关 |
| `max-dict-types` | 20 | 字典类型数 |
| `max-dict-items-per-type` | 50 | 每个字典选项数 |
| `max-dict-bytes` | 8192 | 字典总字节 |
| `max-data-sources` | 10 | 契约个数 |
| `max-contract-bytes` | 4096 | 单契约字节 |
| `max-contract-total-bytes` | 20480 | 契约总字节 |
| `max-metrics` | 10 | 指标个数 |
| `max-metric-bytes` | 8192 | 指标总字节 |
| `max-contract-depth` | 3 | 契约字段深度 |
| `max-contract-fields` | 50 | 契约字段数 |

契约裁剪规则（`SemanticContextEnricher.trimContract`）：

- 只保留 `request`（`method` / `url` / `path` / `params`）与 `responseData`；
- 字段树按深度与字段数截断，数组只保留一个样本元素；
- 其他大字段（示例、脚本、鉴权头）一律丢弃；
- 裁剪后仍超限 → 丢弃该条并告警。

#### 3.5 降级与可观测

- 字典拉不到：告警「字典 X 未取到选项，生成时不要臆造枚举值」，继续生成；
- 数据源不在清单：告警「数据源 X 未在 free-page 清单中找到，生成时不要引用」；
- 契约不可用：告警「契约不可用，字段名未经确认」；
- 指标不可用 / 不存在：告警，继续生成；
- 超限：告警「超过注入上限，部分未注入」。

所有告警进入 `done.result.warnings`（Plan 阶段进入 Plan 响应的 `warnings`），不改变成功 / 失败判定。

#### 3.6 接口与鉴权

- 新增内部接口：`POST /internal/knowledge/metrics/resolve`
  - 入参：`{codes?, query?, moduleId?, limit?}`；
  - 出参：`[{id, code, name, definition, unit, calcMode, granularity, dimensions, dataSourceCodes}]`；
  - 只返回 `status=active`；`X-Internal-Token` 保护，未配置时拒绝所有 `/internal/**`。
- 复用 free-page 现有接口（`dicts/list`、`dataSources/detail`），未新增对外 API。

#### 3.7 兼容性与风险

- `PageGenerateDTO` 未变，Enricher 只读 Plan，前端无需改协议；
- 注入只发生在 `scene.producesPageSchema()` 的场景，结构化场景不受影响；
- 新增网络调用在流建立前、配额获取后，失败会释放配额；
- 未做密级过滤：指标 / 字典 / 数据源目前没有独立密级字段，后续若增加需在注入前过滤。

### 4. B：指标自动关联

#### 4.1 数据模型变更

`rq_doc_metric_link` 增加三列（`sql/V13__metric_link_auto.sql`，全新数据卷已写入 `V8`）：

| 列 | 类型 | 说明 |
| --- | --- | --- |
| `confidence` | DECIMAL(5,4) | 自动匹配置信度 0–1；人工关联为空 |
| `source` | VARCHAR(20) | `manual` / `auto` |
| `status` | VARCHAR(20) | `suggested` / `confirmed` / `rejected` |

唯一键仍是 `(document_id, metric_id, relation_type)`，所以同一对文档-指标只会有一行，靠 `status` 流转。

存量数据回填为 `source=manual`、`status=confirmed`；新增 `idx_status` 便于筛选待确认。

#### 4.2 匹配算法（规则版）

在文档入库、切块写完之后执行（`MetricLinkSuggester`）：

1. 取当前版本切块（≤300）与 active 指标（≤300）；
2. **code 匹配**：正文中出现指标 code（整词，正则 `[A-Za-z][A-Za-z0-9_]{2,31}`）→ 置信度 **0.90**；
3. **name 匹配**：指标名称（≥2 字）出现在正文中 → 置信度 **0.80**；
4. 关系类型：切块类型是 `metric_def` → `defines`，否则 `uses`；
5. 同一指标只保留得分最高的一条证据切块；
6. 每篇文档最多 50 条建议，超出按置信度截断。

为什么先用规则而不是向量：

- 可解释：每条建议都有 `evidence_chunk_id`，能点回原文；
- 可回归：规则变化可写单测；向量阈值难以解释；
- 成本低：导入时同步执行，不额外调用模型或 embedding。

#### 4.3 生命周期

```
自动发现 ──> suggested ──confirm──> confirmed
                  │
                  └──reject──> rejected（不会被再次自动改写）

人工 bind ──> confirmed（source=manual，自动发现不再覆盖）
```

保护规则：

- `source=manual` 或 `status=confirmed/rejected` 的记录，自动发现**不覆盖**；
- 同一文档再次导入新版本：只更新 `auto + suggested` 记录的置信度与证据，不复活已 reject 的；
- 删除文档 / 重新切块会按现有逻辑清理关联（沿用软删除）。

#### 4.4 触发点与失败策略

- `DocumentServiceImpl.importMarkdown` 在 `insertChunks` 之后调用；
- `reindex` 重建切块后同样调用；
- 由 `suggestMetricLinks` 包裹，**任何异常只告警，不影响入库**（fail-open）。

> 代价：匹配在导入事务内同步执行，最大 300×300 次包含判断，通常 <1s。
> 若后续文档很大，可改为事务提交后异步执行（`@TransactionalEventListener(AFTER_COMMIT)`）。

#### 4.5 接口

**绑定（人工）**

```http
POST /api/knowledge/links/metric
{"action":"bind","documentId":1,"metricId":2,"relationType":"defines","evidenceChunkId":10}
```

**确认 / 忽略自动发现**

```http
POST /api/knowledge/links/metric
{"action":"confirm","id":99}
# 或 {"action":"confirm","documentId":1,"metricId":2,"relationType":"defines"}

POST /api/knowledge/links/metric
{"action":"reject","id":99}
```

**查询**

```http
POST /api/knowledge/links/metric
{"action":"list","documentId":1}
```

返回项新增 `confidence` / `source` / `status`；统一关联查询 `links/list` 的指标项同样返回这三个字段。

#### 4.6 新指标候选发现（已实现）

前面 4.2 只匹配**已存在**的指标。文档里出现的新指标没有入口，是「每个指标都要手工录入」的根因。
现在补一条「候选 → 待建列表 → 一键创建」的链路。

**抽取规则**（`MetricCandidateExtractor`）：

| 来源 | 置信度 |
| --- | --- |
| 显式写法「指标：XXX」「指标名称：XXX」 | 0.90 |
| `chunk_type=metric_def` 切块里的后缀词 | 0.80 |
| 普通段落里的后缀词 | 0.65 |
| 同一文档重复出现 | 每次 +0.02，最高 0.95 |

后缀词：`率 / 量 / 均价 / 余额 / 金额 / 占比 / 比例 / 指数 / 单价 / 总量 / 收入 / 成本 / 利润 / 规模 / 增速 / 笔数 / 户数 / 天数`。

清洗与过滤：

- 剥掉开头修饰词（本需求 / 该 / 本月 / 新增 / 统计…）与首尾标点；
- 黑名单（数量、质量、流量、容量、重量、力量、能量、概率、尽量、大量、少量…）；
- 与已有指标按**归一化名称**去重：完全相同，或互相包含且较短者 ≥4 字，视为已存在；
- 单位猜测：率/占比/比例 → `%`；金额类 → `元`；笔数/户数/天数 → `笔/户/天`；`量` 不猜；
- 单篇最多 100 条，按置信度倒序。

**数据模型**：`rq_metric_suggestion`（`sql/V14__metric_suggestion.sql`，全新卷在 `V8`）。

| 字段 | 说明 |
| --- | --- |
| `document_id` / `doc_version` / `chunk_id` | 来源与证据切块 |
| `name` / `normalized_name` | 候选名与归一化名（唯一索引用） |
| `unit_hint` / `definition_snippet` | 单位猜测、证据上下文 |
| `confidence` / `frequency` | 置信度、文档内出现次数 |
| `status` | `pending` / `created` / `ignored` |
| `metric_id` | 创建后指向 `rq_metric.id` |

唯一键 `(document_id, normalized_name)`：重复导入只更新置信度与证据，不重复插入。

**接口**（挂在 `/api/knowledge/metrics` 下）：

```http
POST /suggestions/list          {"status":"pending","documentId":1,"page":1,"pageSize":20}
POST /suggestions/create        {"id":99,"code":"M_CONTRACT_BALANCE","unit":"万元"}
POST /suggestions/batch-create  {"ids":[99,100,101]}
POST /suggestions/ignore        {"id":99}
POST /suggestions/rebuild       {"documentId":1}
```

批量创建逐条处理，单条失败不影响其它，返回 `created / skipped / failed`；
批量上限 50。

**自动关联**：由候选创建指标时，同时建立并确认「来源文档 ↔ 指标」关联
（`relationType=defines`、`source=auto`、`status=confirmed`、`evidenceChunkId=候选证据`）。
已存在关联则直接确认，不再新增。这样批量创建后不需要再逐条手工关联文档。

**批量补关联**：非候选来源的指标（老指标、别处创建的指标）走
`POST /api/knowledge/links/metric/batch`：

```json
{"documentId": 1, "metricIds": [2,3,4], "relationType": "defines"}
```

逐条校验，单条失败进 `failed`，其余照常绑定；上限 100。

**移除错误候选**：`suggestions/delete`（单条）与 `suggestions/batch-delete`（≤100）。

- 逻辑删除，从 pending / ignored 列表消失；
- 删除后按 `documentId + normalizedName` 抑制，重新导入 / 重新抽取不会再生成；
- 已 `created` 的候选不能移除（避免丢失“指标来源文档”的线索），批量时进 `skipped`；
- 与 `ignore` 的区别：ignore 保留记录、标记状态；delete 删除记录并抑制重生。

创建时默认取候选名 / 单位 / 证据片段，**状态固定为 `draft`**：
口径、单位、公式需要人工复核后再启用（`resolve` 只返回 active，draft 不会污染 AI 规划）。
`created` / `ignored` 的候选不会被后续抽取覆盖。

**触发点**：与 4.2 相同，`importMarkdown` 与 `reindex` 之后执行；fail-open，不影响入库。

**为什么不做「自动建 active 指标」**：指标口径错了会同时污染检索、关联和 AI 规划，
而候选只是线索，必须有人确认。自动创建只做到 `draft`，把「录入」降级为「确认 + 补口径」。

#### 4.7 生成侧资源绑定（AI 助手直出）

之前只有 Plan → Generate 链路带资源；编辑器 AI 助手直接调 `page_generate` 时没有资源目录，
模型要么只画样式组件，要么发明不存在的 code，导致校验报 `MISSING_RESOURCE`。

现在补了三层：

1. **平台资源目录 `platformResources`**（`PlatformResourceCatalog`）
   - 页面场景每次生成前拉取真实数据源 / 字典 / 变量 / 指标；
   - 数据源带 code/name，命中需求的额外带裁剪后的 `contract.responseData`；
   - 字典带 `dictType/name/items`，变量带 `code/name/type`，指标带定义/单位/粒度；
   - 注入 `context.extra.platformResources`，失败静默降级。
2. **组件契约注入**（`ComponentCatalogEnricher`）
   - 给每个组件目录项补 `props`（真实 prop 名）与 `bindingProps`（可绑定字段）；
   - 模型不再把 DataCard 写成 `title/value` 这种不存在的 prop。
3. **提示词绑定手册**（`prompts/common/page-schema-guide.md`）
   - 明确绑定块在 `config.api`：`{apiId, sourceField, dictType}`；
   - 明确 DataCard / 图表 / Select / Table 的绑定位置；
   - 禁止编造业务数值，缺失资源写 `warnings`。

校验侧新增 `NO_DATA_BINDING` warning：数据展示组件既没有 `config.api.apiId`、也没有 `{{ vars.xxx }}`
时提示“可能是静态占位”，前端应引导用户补数据源/变量。

> ⚠️ 生成只能引用**已经存在**的资源。环境里只有 2 个数据源（交易类型、租户列表）、
> 3 个字典、0 个变量时，成交电量/均价这类指标没有对应数据源，模型只能给静态占位；
> 这不是提示词能解决的，需要先在数据源 / 字典 / 变量管理里补齐资源。

### 5. 验证清单

- [ ] `mvn -o -pl free-knowledge -am test` 通过（含既有 176 个测试）；
- [ ] `mvn -o -pl free-ai -am test` 通过；
- [ ] 上传一份含指标名的需求文档 → `links/metric` 返回 `suggested`；
- [ ] `confirm` 后再导入同一文档，状态保持 `confirmed`；
- [ ] `reject` 后再导入，状态保持 `rejected`；
- [ ] Plan 引用了 `dictType` / `dataSourceCode` → `done.result.warnings` 中能看到注入超限提示；
- [ ] 断开 free-page / free-knowledge → 生成仍成功，仅 warnings 增加。

### 6. 后续路线

| 优先级 | 事项 | 说明 |
| --- | --- | --- |
| P1 | 页面索引进入检索 | 把 `rq_page_index` + `rq_page_logic` 摘要 chunk 化，`retrieve` 支持 `sources=[document,page]`，RRF 分流 |
| P1 | 生成血缘 | `rq_page_index` 增 `planId / conversationId / generatedAt`，可追溯「哪次 Plan 生成的」 |
| P2 | 新指标候选 | 见 4.6 |
| P2 | 密级过滤 | 注入前按 sensitivity / userId 过滤 |
| P3 | 评估基线 | 修复轮次、校验错误数、人工修改率、采纳率 |

### 7. 已知限制

- 字典 / 数据源 / 指标注入是**按 Plan 文本字段**触发，Plan 没写 code 就不会注入（可在 prompt 中要求写出 code）；
- 契约裁剪是通用的，不区分不同数据源厂商的契约结构；
- 指标匹配只做字面匹配，同义词、缩写、英文名尚未覆盖；
- 单篇文档建议上限 50 条，超长文档可能漏掉低置信度命中。
