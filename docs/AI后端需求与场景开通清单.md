# 后端需求清单与 AI 场景开通方案

> 截至 2026-10-29。前端侧全部代码已就绪，本文只列**后端需要交付/补齐**的内容。
> 完整协议细节见 `docs/AI前端对接文档.md`；本文是它的执行版：现状、待办、验收。

## 0. 结论速览

实测（2026-10-29，网关 `192.168.9.147:8080`，只读，`pageSize=1`）：

| 项 | 实测结果 |
| --- | --- |
| `GET /api/ai/config` | `code=0`，`enabled=true`，`provider=new-api`，`defaultModel=deepseek-flash` |
| 已开通场景 | **只有 `page_generate`（页面生成）、`page_modify`（页面修改）** |
| 会话接口 | `list`（`{list,total}`）、`detail`（`{conversation,messages,hasMore}`）均可用，字段与前端约定一致 |
| 限额 | 输入 60000 字符、上下文 131072 字节、200 次/日、200 万 token/日 |
| 流参数 | `heartbeatSeconds=15`、`timeoutSeconds=180` |

后端待办分两类：

1. **非 AI 接口缺口 3 项**（§1）——其中 `/components/list` 会直接让「组合组件」功能不可用，建议 P0。
2. **AI 场景开通 10 个**（§3）——前端入口、上下文组装、结果解析全部写完；后端只要在 `/ai/config`
   的 `scenes` 里注册编码并接好提示词，**前端不需要发版**即可点亮。

---

## 1. 非 AI 接口缺口

来源：`docs/editor-bootstrap-backend.md` §8（2026-10-26 记录，仍未处理）。前端已按下列方式发请求，
缺口只在后端。

### 1.1 `POST /components/list` 不认 `status` / `includeContent`（P0）

- 前端调用：`{ status: 'published', includeContent: 1, page, pageSize }`。
- 现状：后端只解析 `page / pageSize / keyword / moduleId`。后果：
  - 「组合组件 / 业务组件」面板会列出**全部**组合组件，而不是只有已发布的；
  - 拿不到 `content` 子树快照，拖进画布只有一个空壳。
- 需要：
  1. 支持 `status` 过滤；
  2. `includeContent=1` 时返回 `content`；
  3. 给出 `PgComponent.status`（integer）与 `draft / published / offline / deprecated` 的对应表——
     规格里没有，前端不敢猜。

### 1.2 `/dicts/list` 缺 `dictType` 过滤（P1）

- 现状：前端要拿单个字典，只能按模块拉全量再本地匹配。
- 需要：支持 `dictType`（或 `code`）入参，减少引用解析的请求量与体积。

### 1.3 `/styleSets/list` 无分页 / 关键字（P2，可选）

- 现状：返回裸数组、无请求体，前端按「全量目录」使用。
- 需要：仅当样式集数量会明显增长时再加 `page/pageSize/keyword`；届时前端改为服务端筛选。

### 1.4（可选，需先评估）bootstrap 聚合 reference 解析

- 页面里 `source.mode=reference` 的字典/变量/数据源，目前每个来源模块各 3 条请求。
- 注意：**不能把多个模块合并进一次分页查询**，会截断结果；需要后端先给出分页语义，再排期。

---

## 2. AI 现状：已开通的部分

### 2.1 能力探测 `GET /api/ai/config`

前端据此决定入口是否可用、展示哪些场景与限额。当前返回两个场景：

```json
{
  "enabled": true,
  "reason": null,
  "provider": "new-api",
  "defaultModel": "deepseek-flash",
  "models": ["deepseek-flash", "deepseek-v4-pro", "deepseek-v4-flash"],
  "scenes": [
    { "code": "page_generate", "name": "页面生成", "model": "deepseek-flash", "jsonMode": true },
    { "code": "page_modify", "name": "页面修改", "model": "deepseek-flash", "jsonMode": true }
  ],
  "stream": { "heartbeatSeconds": 15, "timeoutSeconds": 180 },
  "limits": { "maxInputChars": 60000, "maxContextBytes": 131072, "dailyRequests": 200, "dailyTokens": 2000000 }
}
```

语义要求（前端依赖，不能变）：

- `enabled=false` 时，所有 AI 入口禁用并展示 `reason`；
- 返回 `data: null` 时前端按「未启用」处理；
- `scenes[].code` 是前端探测的唯一依据；`jsonMode` 必须为 `true`（结构化场景都靠它）；
- `stream.heartbeatSeconds` 决定前端空闲超时：`max(30s, heartbeatSeconds × 3)`。

### 2.2 流式对话 `POST /api/ai/chat/stream`

- 已开通 `page_generate` / `page_modify`，编辑器「AI 助手」多轮对话可用。
- 事件顺序：`meta` → (`reasoning` / `delta`)* → `ping`* → `done` 或 `error`。
- 流开始前的失败必须是 **JSON 信封**（前端不设 `Accept: text/event-stream`，就是为了让错误能按 JSON 返回）。

### 2.3 会话接口

| 方法 | 路径 | 实测 |
| --- | --- | --- |
| `POST` | `/api/ai/conversations/list` | `data={list,total}`，字段齐全 |
| `GET` | `/api/ai/conversations/detail?id=` | `data={conversation,messages,hasMore}` |
| `POST` | `/api/ai/conversations/rename` | 前端已接（未在本轮探测） |
| `POST` | `/api/ai/conversations/delete` | 前端已接（未在本轮探测） |

---

## 3. 待开通的 AI 场景（后端需交付）

### 3.1 开通机制

前端的做法是：`/ai/config` 的 `scenes` 里**命中即启用**，未命中只展示禁用原因与当前可用场景，
**不会发送未注册的 `scene`**。匹配时忽略大小写：先按 `code` 精确匹配，再按正则兜底。

因此后端开通一个场景 = 下面四件事，缺一不可：

1. `scenes` 表加一条：`code`（下表任一）、`name`、`model`、`jsonMode: true`；
2. 为该场景准备 system prompt，要求**只输出 JSON、不要 Markdown 代码围栏**；
3. `/ai/chat/stream` 按 `scene` 分流，并把模型输出解析进 `done.result`（见 §4.3）；
4. 会话的 `scene` 在第一轮确定，后续请求必须与之一致（前端会沿用 `meta.scene` 重新发送）。

前端入口在场景未开通时**保持可见但禁用**，所以后端注册完成后无需前端发版。

### 3.2 场景清单

| 场景 | 需注册的 `code`（任一） | 前端入口 | context 关键字段 | 期望 `result` |
| --- | --- | --- | --- | --- |
| 接口配置生成 | `api_generate`、`api_draft_generate`、`api_definition_generate`、`datasource_generate`、`interface_generate` | 左栏「页面接口」→ 新建数据源星标 | `apiDraftSchema`（规则/示例）、`currentApi`（新增时为空）、`pageVariables` | `{ api: { name, method, url, description, useMock, requestArgs[], contract: { responseData[], pagination } }, explanation }` |
| 组件结构生成 | `structure_generate`、`component_structure_generate`、`table_columns_generate`、`chart_grids_generate`、`columns_generate` | 表格列配置 / 图表系列配置星标 | `structureSchema`（`target`=`table`/`chart`）、`current`、`sample{knownKeys,rows}`、`responseContract` | 表格：`{ columns: [{ field, title, type, width, visible, align }] }`；图表：`{ grids: [{ title, unit, axis, data[] }] }` |
| Mock 数据生成 | `mock_generate`、`mock_data_generate`、`fake_data_generate` | 接口弹框 → Mock 页签 | `mockSchema`、`api`、`requestArgs`、`responseContract`、`pagination`、`currentMock`、`sample` | 对象或数组（Mock 数据本体；允许外层 `mockData`/`data` 包装，前端会剥离） |
| 契约补全 | `contract_generate`、`contract_complete`、`contract_completion`、`api_contract_generate` | 接口弹框 → 契约页签星标 | `contractSchema`、`pageName`、`api{name,method,url}`、`responseIsArray`、`paths[{path,type,description?}]`、`sample`（截断的响应样例） | `{ notes: [{ path, description, enum? }], pagination?: { listField, totalField }, explanation }` |
| 文案生成 | `copy_generate`、`copywriting_generate`、`label_generate`、`wording_generate` | 左栏「页面大纲」星标 | `copySchema`、`pageName`、`targets[{ targetId, elementId, elementType, elementName, path, field, current }]` | `{ items: [{ targetId, value }], explanation }`；`targetId` 必须取自输入 |
| 事件动作生成 | `action_generate`、`event_action_generate`、`actions_generate`、`event_flow_generate` | 右栏「事件」→ 事件卡片星标 | `actionSchema`（含 `actionTypes`）、`element`、`event{eventName,label}`、`currentActions`、`apis[{apiId,name,method,url,args[]}]`、`variables[{name,type,defaultValue}]` | `{ actions: [{ type, params, continueOnError? }], explanation }`；`type` 限 `callApi`/`refresh`/`message`/`resetVariable`，`apiId` 必须取自输入 |
| 变量生成 | `variable_generate`、`variables_generate`、`page_variable_generate` | 左栏「页面变量」星标 | `variableSchema`（含 `variableTypes`）、`pageName`、`existingVariables[]`、`fields[{field,label,elementType,elementName}]` | `{ variables: [{ name, type, defaultValue, description }], explanation }`；`name` 只能是字母/数字/下划线且不以数字开头，`type` 限 `string`/`number`/`boolean`/`object` |
| 字典生成 | `dict_generate`、`dicts_generate`、`dictionary_generate`、`dict_items_generate` | 左栏「页面字典」星标 | `dictSchema`、`pageName`、`existingDicts[{dictType,dictTypeName,itemCount}]`、`fields[]` | `{ dicts: [{ dictType, dictTypeName, description?, items: [{ code, label }] }], explanation }`；`dictType` 为英文蛇形编码，`code` 不重复 |
| 页面诊断 | `page_diagnose`、`diagnose`、`page_check_diagnose`、`inspection_diagnose`、`health_diagnose` | 「页面体检」→ 运行自检 → AI 诊断 | `diagnoseSchema`、`page{name,module}`、`issueTotal`/`issueTruncated`、`issues[{issueId,severity,category,title,detail,elementId}]`、`runtime{requests[]}` | `{ summary, findings: [{ issueId, severity, title, cause, fix }] }` |
| 样式集生成（管理端） | `style_generate`、`style_set_generate`、`style-set-generate`、`styleset_generate`、`theme_generate` | 「样式集管理」列表头部星标 | `styleSetSchema`（词表/规则/示例）、`currentStyleSet`（有上一版时才带） | `{ name, description, code?, mode, tokens: { --xxx: value } }`；`tokens` 的 key 必须取自词表 |
| 模块变量生成（管理端） | 复用变量生成：`variable_generate`、`variables_generate`、`page_variable_generate` | 「变量管理」列表头部星标 | `variableSchema`（含 `variableTypes`）、`existingVariables[{code,name,valueType,description}]`、`modules[{name}]`、`currentVariable`（有上一版时才带） | 单个对象：`{ code, name, valueType, value, description?, explanation }`；`code` 是模块级变量编码，只用 `{{ vars.code }}` 引用 |
| 字典生成（管理端） | 复用字典生成：`dict_generate`、`dicts_generate`、`dictionary_generate`、`dict_items_generate` | 「数据字典」列表头部星标 | `dictSchema`、`existingDicts[{dictType,dictTypeName,remark,itemCount}]`、`modules[{name}]`、`currentDict`（有上一版时才带） | 单个字典：`{ dictType, dictTypeName, remark?, items: [{ code, label }], explanation? }`；说明字段叫 `remark` |
| 数据源生成（管理端） | 复用接口配置生成：`api_generate` 等 | 「数据源管理」列表头部星标 | `dataSourceSchema`（含 `sourceTypes`/`methods`）、`existingDataSources[{code,name,sourceType,method,url}]`、`modules[{name}]`、`pageVariables[]`、`currentDataSource`（有上一版时才带） | `{ code, name, description?, sourceType, autoLoad?, url?, method?, params?, body?, mockData?, result{code,codeValue,data,msg}, data?, expression?, connection?, sql?, explanation? }`；兼容 `requestArgs[{key,value,mode}]` |

### 3.3 每个场景的硬约束

- 全部要求 `jsonMode: true`。前端解析时会剥代码围栏、容忍正文里混说明文字，但那只是兜底，不要依赖。
- 输出里的 `issueId` / `targetId` / `elementId` / `apiId` 一律按不可信处理：对不上的条目会被丢弃或标记「需确认」。
- **事件动作生成不做事后兜底**：正文里没有可解析 JSON，或动作全部对不上页面接口/变量，直接报错。
- **契约补全是合并而非替换**：`notes[].path` 必须命中现有契约字段树（数组元素写作 `list[].field`），
  已有描述不覆盖；一个字段都没命中时整体报错。
- Mock 数据生成直接返回数据本体，不需要 `{ explanation }` 包装。
- 样式集 `tokens` 只输出与默认值不同的键；颜色用 `#rrggbb`。
- 每个场景的 `message` 可能是用户补充的描述，也可能是前端给的默认指令（如诊断场景），不要假设它一定很长。

---

## 4. 接口契约摘要（后端实现对照）

### 4.1 请求：`POST /api/ai/chat/stream`

```jsonc
{
  "conversationId": "可选，首次不传，后端新建并在 meta 回传",
  "scene": "后端注册的 code",
  "message": "1–60000 字符",
  "context": { /* 见 §3.2；页面场景还带 pageSchema / selectedElementId / componentCatalog / schemaContract / locale */ },
  "pageId": "仅页面场景，可选"
}
```

- 请求头：`Content-Type: application/json`、`Authorization: Bearer <token>`。
- 前端**不设** `Accept: text/event-stream`，流前错误请按 JSON 信封返回。

### 4.2 响应：SSE 事件

| 事件 | 必填字段 | 说明 |
| --- | --- | --- |
| `meta` | `conversationId`、`userMessageId`、`assistantMessageId`、`scene`、`model`、`promptVersion`、`startedAt`、`resultTrusted` | 第一个事件；`scene` 必须与请求一致 |
| `reasoning` | `content` | 模型思考过程，前端只计字数 |
| `delta` | `content` | 正文增量 |
| `ping` | — | 心跳，前端据此续期空闲超时 |
| `done` | `conversationId`、`messageId`、`finishReason`、`content`、`result`、`truncated` | 终止事件 |
| `error` | `code`、`message`、`retryable`、`partial` | 终止事件 |

`done.result` 的形状：

```ts
interface AiStreamDoneResult {
  type: 'full' | 'raw';          // full = 解析出结构化 JSON；raw = 解析失败只有原文
  schema?: Record<string, unknown>; // 结构化结果就在这里（必须是对象，不是字符串）
  explanation?: string;
  warnings?: string[];
  parseOk: boolean;
  validated: boolean;            // 后端恒为 false：校验由前端完成
  schemaBytes?: number;
  schemaHash?: string;
  content?: string;              // type=raw 时的模型原始输出
}
```

前端读取顺序：先取 `result.schema`（对象）；取不到再取 `result.content` / `done.content` 做文本
JSON 提取（剥围栏）。**请优先填 `result.schema`。**

### 4.3 错误码

| code | 含义 | 前端行为 |
| --- | --- | --- |
| `1002` | 未认证 / token 过期 | 提示重新登录，借普通接口触发换牌 |
| `1100` | 会话不存在 / 已删除 | 丢会话 id，下次自动新建 |
| `1200` | 业务校验失败（含 AI 未启用） | 展示后端文案 |
| `5000` | 服务端异常 | 可重试（`retryable`） |

- 业务失败一律 **HTTP 200 + 信封 `code≠0`**；前端不看 HTTP 状态判成败。
- 流中途失败用 `error` 事件；流开始前失败用 JSON 信封。

### 4.4 限额与超时

- `maxContextBytes=131072`：前端会按它截断页面上下文；其余场景（Mock/契约样例）也可能接近上限，请放行。
- `maxInputChars=60000`：`message` 前端已限制。
- 空闲超时：前端 = `max(30s, heartbeatSeconds × 3)`。心跳间隔请勿大于 `heartbeatSeconds`。
- `timeoutSeconds=180`：单次生成总时长上限，超时请发 `error`（`retryable: true`）。

---

## 5. 联调验收清单

后端完成一个场景后，按下面顺序验收（不需要前端改动）：

1. `GET /api/ai/config` 返回的 `scenes` 里出现该 `code`，`jsonMode=true`；
2. 打开对应前端入口，星标按钮从「禁用 + 未开通原因」变为可点击；
3. 发送一次生成，确认事件顺序 `meta → … → done`，且 `meta.scene` 等于请求的 `scene`；
4. `done.result.type='full'`、`schema` 是对象、`validated=false`，前端预览区显示结构化结果；
5. 点「应用」，结果能正确落到画布 / 表单；
6. 故意让模型返回非 JSON：前端应展示「AI 没有返回可识别结果」，不白屏、不崩溃；
7. 重复进入面板二次生成：请求里带上第一次的 `conversationId`，后端能沿用会话；
8. 断网或超时：出现一条后端文案提示，无未捕获 rejection。

按场景建议的验收顺序（依赖关系从少到多）：

1. `mock_generate`（无写回，最容易验证）
2. `copy_generate` → `variable_generate` → `dict_generate`（targetId/name 校验简单）
3. `structure_generate`（表格/图表两种 target）
4. `contract_generate`（合并语义，注意 path 必须命中）
5. `api_generate`（结构最大）
6. `action_generate`（无兜底，最容易暴露输出不稳定）
7. `page_diagnose`（只读，依赖自检报告）
8. `style_generate`（管理端，token 词表校验）

---

## 6. 附：前端代码位置

| 内容 | 位置 |
| --- | --- |
| 流式传输 / 错误类型 | `packages/ai/src/stream/` |
| 场景匹配规则（code 白名单） | `packages/ai/src/scenes.ts` |
| 各场景 context 组装与结果归一 | `packages/ai/src/drafts/` |
| 轻量助手（形态 B） | `packages/ai/src/assistant/` |
| 多轮对话（形态 A） | `packages/ai/src/chat/`、`apps/editor/src/ai/assistant/` |
| 编辑器场景入口 | `apps/editor/src/views/editor/components/**`、`apps/editor/src/ai/` |
| 管理端样式集入口 | `apps/admin/src/views/stylesets/components/AiStyleSetAssistant.tsx` |
| 管理端变量 / 字典 / 数据源入口 | `apps/admin/src/views/{variables,dicts,datasources}/components/Ai*Assistant.tsx` |
