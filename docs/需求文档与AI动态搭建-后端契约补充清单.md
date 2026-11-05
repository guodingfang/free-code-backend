# 需求文档与 AI 动态搭建：后端契约补充清单

> 面向：后端知识库 / AI 服务负责人
> 来源：前端对 [`需求文档与AI动态搭建-前端准备与待确认清单.md`](./需求文档与AI动态搭建-前端准备与待确认清单.md) 的评审
> 核对时间：2026-11-04（对测试网关 `192.168.9.147:8080` 只读探测）
> 用法：本文只列**前端实现所需的最小契约**。每条标「需确认」的，请直接在本文件上补答案或给 OpenAPI / 请求响应样例；未确认前前端只能做静态页面与 mock。

---

## 0. 结论

1. 原文档的信息架构、P0/P1 切分是合理的，组件侧描述与实测一致。
2. **`/api/knowledge/**` 当前在测试网关全部返回 404**，P0 无法联调，需要先确认服务发布计划。
3. P0 的 14 个接口里，只有 `documents/import` 和 `search` 给了响应样例；其余缺字段级契约。
4. P1 的 `/api/ai/page/plan` 与 `/api/ai/page/generate` **没有任何请求/响应字段**，是最大缺口。
5. 现有前端已经具备可复用的 SSE 客户端、页面静态校验、组件目录与 icon 数据；补齐契约后可直接接入，不需要另起一套。

---

## 1. 通用约定（请确认）

| 项       | 前端假设                                                                             | 需确认               |
| -------- | ------------------------------------------------------------------------------------ | -------------------- |
| 信封     | `{ code: number, data: T \| null, message: string }`，HTTP 恒 200，`code === 0` 成功 | 是                   |
| 错误码   | 沿用 `1001 / 1002 / 1003 / 1100 / 1101 / 1102 / 1200 / 5000`                         | 知识库是否新增专用码 |
| Long     | 所有 id、`documentId`、`metricId`、`chunkId`、`planId` 序列化为字符串                | 是                   |
| 时间     | `yyyy-MM-dd HH:mm:ss`（本地时区，无时区后缀）                                        | 是                   |
| 分页请求 | `{ page: number, pageSize: number }`，`page` 从 1 开始                               | 是                   |
| 分页响应 | `{ list: T[], total: number }`；`total` 是筛选后的总数                               | 是                   |
| 可选筛选 | 不传 = 不筛选；空数组 = 不筛选；传 `null` 不建议使用                                 | 是                   |
| 软删除   | 列表默认排除已删除；删除后关联数据是否保留                                           | 是                   |
| 排序     | 列表默认 `updatedAt desc`；需要其他排序时显式给 `sortBy/sortOrder`                   | 是                   |
| 空值     | 字符串字段用 `null` 还是 `''` 需统一；数组字段用 `[]` 还是 `null` 需统一             | 是                   |

---

## 2. 开工前必须解决（阻塞项）

| #   | 阻塞                                  | 影响                     | 需要后端做什么                                           |
| --- | ------------------------------------- | ------------------------ | -------------------------------------------------------- |
| B1  | 知识库接口全部 404                    | P0 所有页面无法联调      | 发布服务；给出可用的测试环境地址与冒烟账号               |
| B2  | 除 import / search 外无响应样例       | 前端无法建 TS 类型       | 按 §4 补每接口的请求/响应字段                            |
| B3  | 检索分页与 `topK` 冲突                | 检索页做不出分页         | 明确用 `page/pageSize`，或说明 `topK` 与分页的关系       |
| B4  | 缺 chunks / versions / links 查询接口 | 文档详情页无法展示       | 补接口或明确 detail 内嵌上限                             |
| B5  | links 只有写，没有查/删               | 关联列表与解除关联做不了 | 补 `links/list`、`links/delete`                          |
| B6  | P1 plan / generate 无契约             | Plan 评审与生成无法开工  | 按 §5 补请求、响应、SSE 事件                             |
| B7  | `validation` 事件不在现有客户端类型里 | 校验结果会显示不出来     | 二选一：把校验放进 `done.result`，或允许前端扩展事件类型 |
| B8  | 字段映射写的是数据源 `result`         | 选不到字段树             | 改为 `contract.responseData`（见 §4.9）                  |

---

## 3. 枚举与字典（需冻结）

以下值前端会写成 TS 联合类型；请确认或给出最终值。

| 字段                    | 前端建议值                                                                       | 需确认                                   |
| ----------------------- | -------------------------------------------------------------------------------- | ---------------------------------------- |
| `docType`               | `requirement` / `design` / `metric` / `other`                                    | 是否还有 `acceptance`、`api` 等          |
| `document.status`       | `draft` / `active` / `archived`                                                  | 是否有 `deleted`；软删是否算状态         |
| `ingestStatus`          | `pending` / `chunked` / `embedded` / `failed`                                    | 失败是独立状态还是靠 `errorMessage` 判断 |
| `sensitivity`           | `public` / `internal` / `confidential`                                           | 默认值、可见性规则                       |
| `chunkType`             | 至少 `requirement` / `metric_def` / `design` / `other`                           | **请给完整列表**，检索过滤器要用         |
| `embeddingStatus`       | `pending` / `done` / `failed` / `skipped`                                        | P0 是否返回                              |
| `metric.status`         | `draft` / `active` / `archived`                                                  | 是否与文档状态共用                       |
| `granularity`           | `day` / `month` / `year`                                                         | 原文档写「日/月/年」，请给英文枚举       |
| `dimensions` 元素       | 建议固定枚举：`month` / `tradeType` / `region` / `customerType` / `voltageLevel` | 是否允许自由字符串                       |
| `calcMode`              | `remote` / `local` / `metric_service`                                            | 是否还有 `manual`                        |
| `linkType`（需求↔页面） | `implements` / `mentions` / `affects`                                            | 是否还有 `depends_on`                    |
| `linkType`（需求↔指标） | `defines` / `uses` / `acceptance`                                                | 是否还有 `measures`                      |
| `link.status`           | `active` / `stale`（目标已删除）                                                 | 是否由后端计算                           |

---

## 4. P0 接口契约

### 4.1 `POST /api/knowledge/documents/list`

请求：

| 字段                | 类型   | 必填 | 说明                               |
| ------------------- | ------ | ---- | ---------------------------------- |
| `page` / `pageSize` | number | 是   | 分页                               |
| `moduleId`          | string | 否   | 按模块筛选；不传 = 全部            |
| `docType`           | string | 否   | §3 枚举                            |
| `status`            | string | 否   | §3 枚举                            |
| `sensitivity`       | string | 否   | §3 枚举                            |
| `keyword`           | string | 否   | 匹配标题还是标题+正文，**请明确**  |
| `tag`               | string | 否   | 单标签精确匹配；多标签如何传请明确 |
| `ownerId`           | string | 否   | 按负责人筛选                       |

响应 `data`：

```ts
interface DocumentListItem {
  id: string;
  code: string;
  title: string;
  docType: string;
  moduleId: string | null;
  moduleName: string | null; // 建议后端联表返回
  status: string;
  sensitivity: string;
  tags: string[];
  ownerId: string | null;
  ownerName: string | null; // 建议后端联表返回
  currentVersion: number;
  chunkCount: number;
  charCount: number;
  ingestStatus: string;
  createdAt: string;
  updatedAt: string;
}
```

需确认：

- `moduleName` / `ownerName` 是否由后端返回；若否，前端需要额外的批量查询接口，不要逐行 N+1。
- `keyword` 的匹配范围；若包含正文，列表查询成本与 `/search` 如何分工。
- 列表是否返回 `errorMessage`（失败原因在列表上要不要展示）。

### 4.2 `POST /api/knowledge/documents/import`

请求：

| 字段          | 类型     | 必填 | 说明            |
| ------------- | -------- | ---- | --------------- |
| `title`       | string   | 是   |                 |
| `moduleId`    | string   | 否   | 空 = 全局       |
| `docType`     | string   | 是   | §3 枚举         |
| `tags`        | string[] | 否   | 默认 `[]`       |
| `sensitivity` | string   | 是   | 默认 `internal` |
| `contentMd`   | string   | 是   | Markdown 原文   |

响应 `data`：

```ts
interface DocumentImportResult {
  documentId: string;
  code: string; // 后端生成规则请说明
  version: number;
  charCount: number;
  headingCount: number;
  chunkCount: number;
  ingestStatus: string;
  errorMessage?: string | null;
}
```

需确认：

- **同步还是异步**：原样例返回 `chunked`，说明切块同步完成；若大文档会转异步，需要 `pending` + 轮询 `documents/detail` 的约定与超时时间。
- 同一 `title` / 同一 `code` 重复导入的行为：拒绝、覆盖、还是新建版本。
- `code` 是否允许前端传入；不允许则由后端生成，规则请给出。
- `contentMd` 最大长度。

### 4.3 `GET /api/knowledge/documents/detail?id=`

建议 `detail` 只返回元数据 + 当前版本摘要，切块与版本列表走独立分页接口（见 §4.10）。若坚持内嵌，请给出上限。

响应 `data`：

```ts
interface DocumentDetail {
  id: string;
  code: string;
  title: string;
  docType: string;
  moduleId: string | null;
  moduleName: string | null;
  status: string;
  sensitivity: string;
  tags: string[];
  ownerId: string | null;
  ownerName: string | null;
  createdAt: string;
  updatedAt: string;
  currentVersion: {
    version: number;
    contentHash: string;
    charCount: number;
    headingCount: number;
    chunkCount: number;
    ingestStatus: string;
    errorMessage: string | null;
    operatorId: string | null;
    operatorName: string | null;
    createdAt: string;
  };
}
```

需确认：

- 关联列表是否随 detail 返回；建议独立（§4.10）。
- `status` 与 `ingestStatus` 的独立性：文档归档后是否还能检索。
- 软删后 detail 返回 1100 还是返回带 `deleted` 标记的数据。

### 4.4 `POST /api/knowledge/documents/update`

请求：

| 字段          | 类型     | 必填 | 说明                                 |
| ------------- | -------- | ---- | ------------------------------------ |
| `id`          | string   | 是   |                                      |
| `title`       | string   | 否   |                                      |
| `moduleId`    | string   | 否   | 传空串/null 表示改为全局，请明确     |
| `docType`     | string   | 否   | 是否允许修改                         |
| `tags`        | string[] | 否   |                                      |
| `sensitivity` | string   | 否   |                                      |
| `status`      | string   | 否   | 状态机请给出                         |
| `contentMd`   | string   | 否   | **更新正文是否自动升版本并重新切块** |

响应 `data`：`{ id, version, ingestStatus, errorMessage? }` 或 `null`，请明确。

需确认：

- `code` 不可变（建议与组件 code 一致）。
- 只改元数据是否产生新版本；建议不产生。
- 改正文后旧版本是否保留、是否可回滚。
- `status` 允许的流转：`draft → active → archived` 是否可逆。

### 4.5 `POST /api/knowledge/documents/delete`

请求：`{ id: string }`。

需确认：

- 软删实现；列表是否默认隐藏。
- 关联关系（links）与切块是否级联删除/保留。
- 能否恢复；P0 是否要恢复入口。
- 删除已被页面引用的需求时，是否返回 `1102`。

### 4.6 `POST /api/knowledge/documents/reindex`

请求：

| 字段      | 类型   | 必填 | 说明            |
| --------- | ------ | ---- | --------------- |
| `id`      | string | 是   |                 |
| `version` | number | 否   | 不传 = 当前版本 |

响应：`{ ingestStatus, chunkCount?, errorMessage? }`。

需确认：

- 同步/异步；异步时 `ingestStatus` 如何轮询、预计耗时。
- 重复触发是否幂等；是否有频率限制。
- 失败后重试是否复用同一版本。

### 4.7 `POST /api/knowledge/search`

请求（**用分页，不用 topK**）：

```json
{
  "query": "中长期分析",
  "filters": {
    "moduleId": "101",
    "docType": "requirement",
    "chunkTypes": ["metric_def", "requirement"],
    "tags": ["电力交易"]
  },
  "page": 1,
  "pageSize": 20
}
```

响应 `data`：

```ts
interface SearchResult {
  list: SearchHit[];
  total: number;
  fallback: boolean;
}

interface SearchHit {
  chunkId: string;
  documentId: string;
  documentTitle: string;
  version: number;
  headingPath: string;
  chunkType: string;
  score: number;
  snippet: string; // 纯文本，前端负责转义
  highlights?: string[]; // 命中的词，前端据此高亮
  metricCodes: string[];
}
```

需确认：

- `topK` 是否保留；若保留，与 `page/pageSize` 的优先级。
- 高亮由谁做：建议后端返回 `highlights`（词列表）+ 纯文本 `snippet`，前端转义后再标记；不要返回 HTML。
- `confidential` 文档的检索规则：默认排除，还是需要显式权限；**必须在服务端过滤**。
- `filters` 是否支持 `sensitivity`、`ownerId`、时间范围。
- `score` 的量纲（0–1 还是任意值），前端是否展示。
- `fallback=true` 的判定条件与文案。

### 4.8 指标维护

#### `POST /api/knowledge/metrics/list`

请求：`{ page, pageSize, keyword?, moduleId?, status?, calcMode? }`。

响应项：

```ts
interface MetricItem {
  id: string;
  code: string;
  name: string;
  definition: string;
  unit: string;
  granularity: string;
  dimensions: string[];
  calcMode: string;
  formulaRef: string | null;
  moduleId: string | null;
  moduleName: string | null;
  status: string;
  ownerId: string | null;
  ownerName: string | null;
  createdAt: string;
  updatedAt: string;
}
```

#### `POST /api/knowledge/metrics/create`

请求字段同上（不含 `id` / 时间 / owner，owner 取登录用户）；响应 `{ id }` 或完整 `MetricItem`，请明确。

#### `POST /api/knowledge/metrics/update`

请求：`id` + 可选字段。**`code` 不可变**，传了不同值请返回 `1001`。

#### `POST /api/knowledge/metrics/delete`

请求 `{ id }`。需确认：已被数据源映射或页面引用时返回 `1102` 还是级联失效。

其他需确认：

- `formulaRef` 是纯文本还是引用对象（如 `{ type: 'expression', value: '...' }`）。
- `dimensions` 是否固定枚举、顺序是否有语义。
- `calcMode=local` 时后端是否执行公式；P0 前端只读展示。
- 指标是否有 `code` 唯一性与大小写规则。

### 4.9 关联编辑（links）

三个写接口的请求：

```ts
// POST /api/knowledge/links/page
{ documentId: string; pageId: string; linkType: string; pageVersion?: number | null }

// POST /api/knowledge/links/metric
{ documentId: string; metricId: string; linkType: string; evidenceChunkId?: string | null }

// POST /api/knowledge/links/data-source
{
  metricId: string;
  dataSourceId: string;
  env: 'dev' | 'test' | 'pre' | 'prod';
  priority: number;
  fieldMappings: Array<{
    sourcePath: string; // 相对 contract.responseData，如 "list[].amount"、"total"
    metricField: string; // 指标字段/维度名，如 "amount"、"month"
    transform?: string | null;
  }>;
}
```

响应：`{ id }` 或 `null`，请明确。

需确认：

- 重复关联是 upsert 还是返回 `1101`；建议同 `(source, target, linkType)` upsert。
- `pageVersion` 为空 = 关联页面本身还是当前版本。
- `evidenceChunkId` 是否必须属于同一 `documentId`。
- `env` 是否必填；一个指标多个环境是否算多条映射。
- `priority` 的唯一性与排序规则。
- `sourcePath` 的数组语法请统一（建议 `list[]` / `list[].amount`），并说明是否相对 `contract.responseData`。
- **字段树来源更正**：原文档写「从数据源 `result` 选择」不准确。`ApiDefinition.result` 是信封映射（`{ code, codeValue, data, msg }`），字段树在 `ApiDefinition.contract.responseData`。请按后者定义 `sourcePath`。
- 数据源列表接口 `/dataSources/list` 当前不返回 `contract`；字段选择器需要 `/dataSources/detail` 返回 `contract.responseData`，请确认该字段可用。

### 4.10 缺失的查询接口（P0 需要）

| 接口（建议）                        | 方法 | 用途     | 关键字段                                                       |
| ----------------------------------- | ---- | -------- | -------------------------------------------------------------- |
| `/api/knowledge/documents/chunks`   | POST | 切块分页 | `{ documentId, version?, page, pageSize }` → `{ list, total }` |
| `/api/knowledge/documents/versions` | POST | 版本列表 | `{ documentId, page, pageSize }` → `{ list, total }`           |
| `/api/knowledge/links/list`         | POST | 双向查询 | `{ sourceType, sourceId, targetType? }` → `{ list }`           |
| `/api/knowledge/links/delete`       | POST | 解除关联 | `{ id }`                                                       |
| `/api/knowledge/metrics/detail`     | GET  | 指标详情 | `?id=` → `MetricItem`                                          |

`links/list` 返回项：

```ts
interface LinkItem {
  id: string;
  sourceType: 'document' | 'page' | 'metric' | 'dataSource';
  sourceId: string;
  sourceName: string;
  targetType: 'document' | 'page' | 'metric' | 'dataSource';
  targetId: string;
  targetName: string;
  linkType: string;
  evidenceChunkId: string | null;
  env?: string | null;
  priority?: number | null;
  fieldMappings?: Array<{ sourcePath: string; metricField: string; transform?: string | null }>;
  stale: boolean; // 目标已删除
  createdAt: string;
}
```

需确认：

- `targetName` / `sourceName` 由后端返回，避免前端逐条查。
- `stale` 由后端计算；前端只负责展示「已失效」并允许解除。
- 反向查询（页面详情 → 需求）用同一个接口传 `sourceType=page`。
- `/requirements/list` 若保留，响应形状必须与 `documents/list` 一致；否则建议删除，统一走 `documents/list?docType=requirement`。

### 4.11 依赖的既有接口确认

| 接口                                    | 用途            | 需确认                                                                                                 |
| --------------------------------------- | --------------- | ------------------------------------------------------------------------------------------------------ |
| `POST /api/components/list`             | Plan 换组件候选 | `status` 传 **`1`**，不是 `published`（实测传 `"published"` 会被忽略，返回与 `status=1` 相同的 54 条） |
| `GET /api/components/detail?id=`        | 取组件 `schema` | 返回 `schema` 的完整结构；icon 已在列表返回                                                            |
| `POST /api/modules/list`                | 模块下拉        | 无请求体、返回全量（现有行为）                                                                         |
| `POST /api/users/list`                  | owner 下拉      | 是否按权限过滤                                                                                         |
| `POST /api/pages/list`                  | 关联页面搜索    | 是否支持 `keyword` / `moduleId`；返回 `name` / `moduleId`                                              |
| `POST /api/dataSources/list` + `detail` | 指标↔数据源     | list 是否需要返回 `contract`；若否，detail 必须返回                                                    |

---

## 5. P1 接口契约

### 5.1 `POST /api/ai/page/plan`

请求（前端建议）：

```ts
interface PagePlanRequest {
  conversationId?: string; // 首次不传
  message: string; // 用户需求，1–60000 字符
  context: {
    pageId?: string; // 修改已有页面时传
    moduleId?: string | null;
    pageSchema?: Record<string, unknown>; // 修改场景传当前页面
    knowledgeFilters?: {
      moduleId?: string;
      docType?: string;
      tags?: string[];
    };
    componentCatalog?: Array<{ type: string; name?: string }>;
    locale?: string;
  };
}
```

响应（前端建议）：

```ts
interface PagePlanResponse {
  planId: string;
  conversationId: string;
  summary: string;
  sections: PlanSection[];
  citations: PlanCitation[];
  risks: string[];
  openQuestions: string[];
  confidence: number; // 0–1
}

interface PlanSection {
  sectionId: string;
  title: string;
  purpose: string;
  componentType: string; // 组件 code（element.type）
  componentName?: string;
  layout?: string;
  dataSources: Array<{
    dataSourceId?: string;
    name: string;
    env?: string;
  }>;
  fieldMappings: Array<{
    metricCode?: string;
    sourcePath: string;
    targetField: string;
  }>;
  metricCodes: string[];
  citations: string[]; // PlanCitation.id
  confidence: number;
}

interface PlanCitation {
  id: string;
  documentId: string;
  chunkId: string;
  title: string;
  headingPath: string;
  snippet: string;
  version: number;
}
```

需确认：

- Plan 是一次性 JSON 还是 SSE；原文档只给了路径，**请明确**。
- `componentType` 用 `code` 还是数据库 `id`；建议用 `code`，与 `element.type` 一致。
- `dataSources[].dataSourceId` 是具体数据源还是逻辑名称；若 AI 只能给名称，前端需要 `name → id` 的匹配规则。
- `risks` / `openQuestions` 是字符串还是 `{ level, message }` 对象；建议后者。
- `confidence` 的量纲与展示阈值。
- 是否返回 `usage`、`model`、`promptVersion`。
- 上下文大小上限；现有编辑器 AI 的页面上下文上限是 **128KB**，超出后端以 `1001` 拒绝。

### 5.2 `POST /api/ai/page/generate`（SSE）

请求（前端建议）：

```ts
interface PageGenerateRequest {
  planId: string;
  conversationId: string;
  plan: PagePlanResponse; // 用户修改后的完整 plan
  pageId?: string; // 已有页面时传；新页面先 create 再 update
  locale?: string;
}
```

**必须与现有 `packages/ai` 的流解析兼容**：

- `Content-Type: text/event-stream`；流开始前的失败按 `application/json` 返回信封。
- SSE 帧：`event: <name>` + `data: <json>` + 空行。
- 事件名：`meta`、`reasoning`、`delta`、`ping`、`done`、`error`（`validation` 见 §5.3）。
- `meta` 必须含 `conversationId`、`userMessageId`、`assistantMessageId`、`scene`、`model`、`promptVersion`、`startedAt`、`resultTrusted`。
- `done` 必须含 `conversationId`、`messageId`、`finishReason`、`content`、`result`；`result` 含 `type`（`full` / `raw`）、`parseOk`、`validated`、`schema`、`warnings`；`truncated` 在 `done` 顶层。
- `error` 载荷：`{ code, message, retryable, conversationId?, assistantMessageId?, partial }`。
- `ping` 建议 15s；客户端空闲超时 `max(30s, heartbeat × 3)`。
- 单用户同时只允许一条流；并发时返回什么错误码请明确。

需确认：

- `plan` 传全量还是只传 diff；前端建议全量，后端负责校验。
- `pageId` 不存在时是否允许生成（建议不允许，先 `/pages/create`）。
- `scene` 的取值：`page_generate` / `page_modify`，还是新增 `page_plan`。
- `done.result.validated` 的语义：现有接口恒为 `false`（校验由前端做）；新接口若后端做校验，必须在真正校验过时才置 `true`。
- 输出上限：现有模型 `completionTokens` 封顶 **12288**，`finishReason=length` 时 `result.type=raw`、`truncated=true`。整页生成容易截断，请说明分片/续写策略。

### 5.3 校验结果

二选一，请后端拍板：

**方案 A（推荐，兼容现有客户端）**：把校验结果放进 `done.result`：

```ts
interface AiValidationResult {
  validated: boolean;
  errors: Array<{ code: string; path: string; message: string }>;
  warnings: string[];
}
// done.result.validation?: AiValidationResult
```

**方案 B**：新增 `validation` 事件。现有客户端会**忽略未知事件**，需要前端先扩展 `packages/ai` 的事件类型；在后端未确认前不要按此实现。

`path` 格式要求（两种方案都适用）：

- 用 JSON Pointer 定位 `PageSchema`，例如 `/elementsMap/<elementId>/config/props/title`、`/elements/0/elements/2`。
- 或返回 `{ elementId, field }`，前端自己拼路径。
- 必须保证 `elementId` 在 `elementsMap` 中存在；否则前端无法跳转。

### 5.4 预览与保存

| 项                         | 现状                                                                                      | 需确认                                                                                             |
| -------------------------- | ----------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------- |
| 预览                       | `GET /api/pages/published?env=dev` 需要登录（不是匿名）                                   | 原文档 Q9 写「匿名读取」与实现不符，请改为「带登录态」；admin 预览到 renderer 的令牌传递方式请明确 |
| 保存                       | `POST /api/pages/update` 必须带已存在的 `id`；`/pages/create` 只收 `name` / `description` | 生成流程改为「先 create 拿 pageId，再 update schema」；不要把临时 id 写到后端                      |
| `schemaVersion` / `planId` | `PageSchema` 无这两个字段，但后端按不透明 JSON 存储，加字段可透传                         | 请确认保存/读取不裁剪未知字段                                                                      |
| 发布                       | 生成后只存草稿，不自动发布                                                                | 与 Q13 一致                                                                                        |

---

## 6. 原文档需要修订的地方

| 位置        | 原文                                                | 建议                                                      |
| ----------- | --------------------------------------------------- | --------------------------------------------------------- |
| §2.5 / §2.6 | 字段映射从 `result` 选择                            | 改为 `contract.responseData`；`result` 只是信封映射       |
| §2.4        | 请求只有 `topK`                                     | 补 `page` / `pageSize`，或说明 Q4 的分页如何实现          |
| §3          | `status=published`                                  | 改为 `status=1`（组件状态是 `0/1/2/3`，没有 `published`） |
| §3          | 接口表                                              | 补 chunks / versions / links 查询、metrics/detail         |
| §4.2        | 事件列表含 `validation`                             | 标注「现有客户端未支持，需二选一」                        |
| §5.1 Q8     | 不支持则前端生成临时 id                             | 临时 id 无法在后端 update；改为先 create                  |
| §5.2 Q9     | 匿名读取                                            | 改为需登录                                                |
| §7          | P0-1 4–5 天等排期                                   | 契约冻结前只能做壳；补齐契约后按 §7 重新评估              |
| 文首        | 引用 `架构选型分析.md`、`电力交易中长期分析示例.md` | 仓库中未找到这两份文件，请补链接或删除引用                |

---

## 7. 对 Q1–Q13 的前端答复

| 编号 | 前端答复                                                 | 需要后端配合                                                      |
| ---- | -------------------------------------------------------- | ----------------------------------------------------------------- |
| Q1   | 放 admin                                                 | 提供菜单编码与权限点                                              |
| Q2   | 接受粘贴 Markdown，P0 不做文件上传                       | 确认 `contentMd` 上限                                             |
| Q3   | 按模块 + owner 展示；ACL 后置                            | `confidential` 必须在服务端过滤                                   |
| Q4   | 需要高亮与分页；导出后置                                 | 补分页参数与 `highlights`                                         |
| Q5   | 允许一对多；默认关联页面，可选版本                       | 明确 `pageVersion` 语义                                           |
| Q6   | 必须从契约字段选择，禁止手填                             | 改为 `contract.responseData`，并确认 `/dataSources/detail` 返回它 |
| Q7   | 可以加 `schemaVersion` / `planId`                        | 确认后端存储不裁剪未知字段                                        |
| Q8   | 不支持无 `pageId` 保存；改为先 create 再 update          | 确认 create 返回 `id`                                             |
| Q9   | 预览需登录，不是匿名                                     | 明确 admin 预览的令牌传递                                         |
| Q10  | v1 只做增删/排序/换组件/换数据源                         | 换组件类型必须清空旧 props/style；换数据源必须清空字段映射        |
| Q11  | 数据源由前端执行，凭据不入页面                           | 需要凭据的接口走后端代理；AI plan 不得携带凭据                    |
| Q12  | 忽略未知事件；AbortController 取消；`retryable` 决定重试 | 保持现有错误载荷                                                  |
| Q13  | 不自动发布，只存草稿                                     | 无                                                                |

---

## 8. 联调前置与验收

### 8.1 前置

- [ ] 知识库服务在测试网关可用，`documents/list` 返回 `code=0`
- [ ] 每个 P0 接口至少有一组请求/响应样例（或 OpenAPI）
- [ ] 准备 1 篇需求文档、1 个指标、1 条「需求↔页面」、1 条「指标↔数据源」种子数据
- [ ] 准备一个 `confidential` 文档用于验证检索过滤
- [ ] 准备一个失败场景（切块失败 / `5000`）用于验证错误态
- [ ] P1 提供一个可复现的 SSE 样例（含 `meta → delta → validation → done`）

### 8.2 验收

- [ ] 文档导入后能看到切块数、版本、`ingestStatus`
- [ ] 检索「中长期」能命中并分页，高亮正确，空结果有兜底提示
- [ ] 文档详情能看版本、切块、关联，并能重建索引
- [ ] 指标能建、能改（code 不可变）、能删（被引用时给明确错误）
- [ ] 关联能建、能查、能解除，目标删除后显示「已失效」
- [ ] Plan 能展示 sections / citations / risks / openQuestions，并能编辑
- [ ] 生成 SSE 可取消、可重试，`validation` 能定位到元素
- [ ] `validated=false` 时禁止保存；保存后预览可见

---

## 9. 附：可直接采用的样例

### 9.1 `documents/list` 响应

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "list": [
      {
        "id": "501",
        "code": "REQ-2026-001",
        "title": "电力交易中长期分析需求",
        "docType": "requirement",
        "moduleId": "101",
        "moduleName": "电力交易",
        "status": "active",
        "sensitivity": "internal",
        "tags": ["电力交易", "中长期"],
        "ownerId": "12",
        "ownerName": "张三",
        "currentVersion": 3,
        "chunkCount": 12,
        "charCount": 1820,
        "ingestStatus": "embedded",
        "createdAt": "2026-10-20 09:12:00",
        "updatedAt": "2026-11-03 16:40:00"
      }
    ],
    "total": 1
  }
}
```

### 9.2 `documents/detail` 响应

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "id": "501",
    "code": "REQ-2026-001",
    "title": "电力交易中长期分析需求",
    "docType": "requirement",
    "moduleId": "101",
    "moduleName": "电力交易",
    "status": "active",
    "sensitivity": "internal",
    "tags": ["电力交易", "中长期"],
    "ownerId": "12",
    "ownerName": "张三",
    "createdAt": "2026-10-20 09:12:00",
    "updatedAt": "2026-11-03 16:40:00",
    "currentVersion": {
      "version": 3,
      "contentHash": "sha256:9f2c...",
      "charCount": 1820,
      "headingCount": 6,
      "chunkCount": 12,
      "ingestStatus": "embedded",
      "errorMessage": null,
      "operatorId": "12",
      "operatorName": "张三",
      "createdAt": "2026-11-03 16:40:00"
    }
  }
}
```

### 9.3 `search` 响应

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "list": [
      {
        "chunkId": "7001",
        "documentId": "501",
        "documentTitle": "电力交易中长期分析需求",
        "version": 3,
        "headingPath": "2. 指标定义",
        "chunkType": "metric_def",
        "score": 0.91,
        "snippet": "M001 合约电量：当月已签中长期合约电量合计…",
        "highlights": ["中长期"],
        "metricCodes": ["M001", "M002"]
      }
    ],
    "total": 3,
    "fallback": false
  }
}
```

### 9.4 `links/list` 响应

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "list": [
      {
        "id": "9001",
        "sourceType": "document",
        "sourceId": "501",
        "sourceName": "电力交易中长期分析需求",
        "targetType": "page",
        "targetId": "88",
        "targetName": "中长期交易分析看板",
        "linkType": "implements",
        "evidenceChunkId": "7001",
        "stale": false,
        "createdAt": "2026-11-03 17:00:00"
      }
    ]
  }
}
```

### 9.5 `page/plan` 响应

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "planId": "p_20261104_001",
    "conversationId": "c_20261104_001",
    "summary": "按需求文档生成中长期交易分析看板",
    "sections": [
      {
        "sectionId": "s1",
        "title": "指标概览",
        "purpose": "展示合约电量、成交均价等核心指标",
        "componentType": "TinyColumn",
        "componentName": "迷你柱状图",
        "layout": "grid-3",
        "dataSources": [{ "dataSourceId": "301", "name": "中长期交易指标", "env": "prod" }],
        "fieldMappings": [{ "metricCode": "M001", "sourcePath": "list[].amount", "targetField": "value" }],
        "metricCodes": ["M001"],
        "citations": ["cit1"],
        "confidence": 0.86
      }
    ],
    "citations": [
      {
        "id": "cit1",
        "documentId": "501",
        "chunkId": "7001",
        "title": "电力交易中长期分析需求",
        "headingPath": "2. 指标定义",
        "snippet": "M001 合约电量：当月已签中长期合约电量合计…",
        "version": 3
      }
    ],
    "risks": ["数据源字段与指标口径未完全对齐"],
    "openQuestions": ["成交均价是否含税？"],
    "confidence": 0.82
  }
}
```

### 9.6 SSE 帧样例

```text
event: meta
data: {"conversationId":"c_001","userMessageId":"u_001","assistantMessageId":"a_001","scene":"page_generate","model":"...","promptVersion":"...","startedAt":"2026-11-04T08:00:00Z","resultTrusted":true}

event: delta
data: {"content":"{\"elements\":["}

event: validation
data: {"validated":true,"errors":[],"warnings":["section s2 未绑定数据源"]}

event: done
data: {"conversationId":"c_001","messageId":"a_001","finishReason":"stop","content":"...","result":{"type":"full","schema":{},"parseOk":true,"validated":true,"warnings":[]},"truncated":false}
```

> 注意：若采用方案 B（`validation` 事件），前端需先扩展 `packages/ai`；否则请改用 `done.result.validation`。

---

## 10. 版本与联系

| 日期       | 变更                                                              | 人   |
| ---------- | ----------------------------------------------------------------- | ---- |
| 2026-11-04 | 初版：基于前端评审与测试网关探测                                  | 前端 |
| 2026-11-04 | 补充 §11 后端逐条答复；按答复调整 free-knowledge / free-page 契约 | 后端 |
| 2026-11-04 | 补充 §12 前端复核（实测）；§13 后端对复核的答复                   | 前端 / 后端 |

---

## 11. 后端答复（2026-11-04）

> 本节由后端按**当前代码**逐条核对后补充，作为 P0 联调基线；与正文冲突时以本节为准。
> 本次已同步调整 `free-knowledge` / `free-page`（构建通过，free-knowledge 单元测试通过），
> 新增迁移脚本 `sql/V9__contract_fields.sql`。

### 11.1 阻塞项结论（B1–B8）

| #   | 结论                                                                    | 后端动作 / 前端需要知道的                                                                 |
| --- | ----------------------------------------------------------------------- | ----------------------------------------------------------------------------------------- |
| B1  | **代码已就绪，404 是部署/路由问题**，不是缺接口                         | 按 §11.7 检查 Nacos 注册、网关路由、JWT；`/api/knowledge/**` **必须登录**，没有匿名白名单 |
| B2  | 本节约定了每个 P0 接口的字段与限制                                      | 逐接口见 §11.4；`Long` 序列化为字符串、`total` 是数值、时间为 `yyyy-MM-dd HH:mm:ss`       |
| B3  | **以 `page` / `pageSize` 为准**；`topK` 仅作兼容别名                    | `pageSize` 优先；只传 `topK` 时当作 `pageSize`，上限 50；`page` 从 1 开始                 |
| B4  | 已补 `documents/chunks`、`documents/versions`；`detail` 只内嵌**预览**  | `detail` 内嵌前 200 块（每块截断 500 字，`truncated=true`）+ 全部版本（版本数通常很小）   |
| B5  | 已补 `links/list`、`links/delete`                                       | 支持 `document/page/metric/dataSource` 四个方向；返回 `sourceName/targetName/stale`       |
| B6  | P1 契约基本接受，**`validation` 放进 `done.result`**，不新增 SSE 事件   | 见 §11.6；新增类接口在 P1 实现，不在本次 P0 交付内                                        |
| B7  | 采用**方案 A**：`done.result.validation`                                | 现有客户端不用扩展事件类型；`validation` 结构见 §11.6                                     |
| B8  | `pg_data_source` 新增 `contract` 字段，**`detail` 返回、`list` 不返回** | 需执行 V9 迁移；`sourcePath` 相对 `contract.responseData`；`result` 仍是信封映射          |

### 11.2 通用约定（逐条确认）

| 项       | 结论                                                                                                                    |
| -------- | ----------------------------------------------------------------------------------------------------------------------- |
| 信封     | 是：`{ code, data, message }`，HTTP 恒 200，`code === 0` 成功                                                           |
| 错误码   | 沿用现有码，**不新增知识域专用码**；P0 删除被引用文档/指标**不返回 1102**（见 §11.4.5、§11.4.8）                        |
| Long     | 是：所有包装类型 `Long`（id、documentId、metricId、chunkId、moduleId、ownerId…）序列化为字符串                          |
| 数值     | `total`、`version`、`chunkCount`、`priority`、`score` 是**数值**，不是字符串                                            |
| 时间     | 是：`yyyy-MM-dd HH:mm:ss`（北京时间，无时区后缀）                                                                       |
| 分页请求 | 是：`{ page, pageSize }`，`page` 从 1 开始；非法值回落默认值                                                            |
| 分页响应 | 是：`{ list, total }`；`total` 是**筛选后的总数**（真实 SQL COUNT）                                                     |
| 可选筛选 | 不传 / `null` / 空数组 = 不筛选；数组字段返回 `[]`，字符串缺省返回 `null`                                               |
| 软删除   | 列表默认排除已删；文档删除**不级联关联记录**（见 §11.4.5）                                                              |
| 排序     | 文档 / 指标 `updatedAt desc`；版本 `version desc`；切块 `chunkNo asc`；关联 `createdAt desc`；数据源绑定 `priority asc` |
| 名称字段 | `ownerName` 返回（快照）；**`moduleName` 暂不返回**，前端用一次 `POST /api/modules/list` 建映射                         |

### 11.3 冻结枚举（后端最终值）

| 字段                    | 最终值                                                              | 说明                                                        |
| ----------------------- | ------------------------------------------------------------------- | ----------------------------------------------------------- |
| `docType`               | `requirement` / `design` / `metric` / `other`                       | 没有 `acceptance` / `api`；验收属于 `chunkType`             |
| `document.status`       | `draft` / `active` / `archived`                                     | 软删是独立字段，不是状态；状态流转不做限制                  |
| `ingestStatus`          | `pending` / `chunked` / `failed`                                    | P0 同步切块，**没有** `embedded`；失败原因看 `errorMessage` |
| `sensitivity`           | `public` / `internal` / `confidential`                              | 默认 `internal`                                             |
| `chunkType`             | `requirement` / `metric_def` / `acceptance` / `table` / `narrative` | 完整列表，无 `design` / `other`                             |
| `embeddingStatus`       | `pending` / `done` / `failed` / `skipped`                           | 库内存 `none`，对外映射为 `skipped`；P0 恒为 `skipped`      |
| `metric.status`         | `draft` / `active` / `archived`                                     | 默认 `active`，与文档状态同名但独立                         |
| `granularity`           | `day` / `month` / `year`                                            | 可空                                                        |
| `dimensions` 元素       | **自由字符串**                                                      | 最多 20 个、每个 ≤50 字符；不做枚举校验                     |
| `calcMode`              | `remote` / `local` / `metric_service`                               | `local` 在 P0 **只存不执行**                                |
| `linkType`（需求↔页面） | `implements` / `mentions` / `affects`                               | 缺省 `implements`                                           |
| `linkType`（需求↔指标） | `defines` / `uses` / `acceptance`                                   | 缺省 `defines`                                              |
| `env`                   | `test` / `pre` / `prod`                                             | **不接受 `dev`**；`dev` 只用于页面预览，不落库              |
| 关联失效                | 不存 `link.status`，由 `links/list` 计算 `stale: boolean`           | 见 §11.4.9                                                  |

### 11.4 P0 接口最终契约

#### 11.4.1 `POST /api/knowledge/documents/list`

- 请求：`page`/`pageSize`（默认 1/10，上限 100）、`moduleId`、`docType`、`status`、`sensitivity`、`keyword`、`tag`、`ownerId`。
- `keyword` **只匹配标题**（`title LIKE %keyword%`）；正文检索走 `/search`，两者分工明确。
- `tag` 只支持**单标签精确匹配**（`JSON_CONTAINS`）；多标签 P0 不支持。
- 响应项：`id`、`code`、`title`、`docType`、`sourceType`、`moduleId`、`status`、`sensitivity`、`ownerId`、`ownerName`、`tags`、`currentVersion`、`chunkCount`、`charCount`、`ingestStatus`、`errorMessage`、`createdAt`、`updatedAt`。
- **不返回** `moduleName`；`ownerName` 是导入时的用户名快照。

#### 11.4.2 `POST /api/knowledge/documents/import`

- 字段：`title`（必填，≤255）、`moduleId`、`docType`（默认 `other`）、`tags`（≤20 个，每个 ≤50）、`sensitivity`（默认 `internal`）、`contentMd`（必填，**≤2,000,000 字符**）、可选 `documentId`。
- `documentId` 为空 = 新建文档；**传已有 `documentId` = 追加新版本**（导入同文档的新正文）。
- `contentHash` 未变化时**幂等返回已有版本**，不重复切块。
- 同步完成（解析 + 切块 + 结构化过滤字段落库），响应：
  `{ documentId, code, version, charCount, headingCount, chunkCount, ingestStatus, errorMessage }`。
- `code` 规则：`DOC-{雪花ID}`，创建后不可改。

#### 11.4.3 `GET /api/knowledge/documents/detail?id=`

- 返回：文档元数据 + `currentVersion`（对象）+ `versions`（全部版本，按 `version desc`）+ `chunks`（**前 200 块预览**，每块超过 500 字截断并置 `truncated=true`）+ `pageLinks` + `metricLinks`。
- 完整切块 / 版本分页用 §11.4.10 的独立接口。
- `currentVersion` 字段：`version`、`contentHash`、`charCount`、`headingCount`、`chunkCount`、`parserVersion`、`chunkerVersion`、`ingestStatus`、`errorMessage`、`operatorId`、`operator`、`createdAt`、`updatedAt`。
- 已软删文档返回 **1100**。

#### 11.4.4 `POST /api/knowledge/documents/update`

- **只更新元数据**：`title`、`moduleId`、`docType`、`tags`、`sensitivity`、`status`。**没有 `contentMd`**，改正文走 `import` 追加版本。
- 只改元数据**不产生新版本**；旧版本全部保留，可通过 `versions` 查看，但 P0 没有「回滚到某版本」接口。
- `moduleId` 传 `null` = **不修改**；P0 没有「改为全局」的显式写法（如需请先约定新字段）。
- `status` 在 `draft / active / archived` 间自由流转，无状态机限制。
- 响应：完整 `DocumentVO`（同 §11.4.1 列表项）。

#### 11.4.5 `POST /api/knowledge/documents/delete`

- 请求 `{ id }`；软删文档 + 其版本 + 切块。
- **关联记录（links）不级联删除**：页面 / 指标反向查询时目标文档缺失，`stale=true`；按该文档正向查询返回 1100。
- 不检查页面引用，**不返回 1102**；P0 无恢复入口。
- 响应 `null`。

#### 11.4.6 `POST /api/knowledge/documents/reindex`

- 同步执行；同一版本重复触发是**幂等**的（先删该版本切块再重建），P0 无频率限制。
- 复用原版本号与 Mongo 原文，不新建版本。
- 响应：`{ documentId, version, charCount, headingCount, chunkCount, ingestStatus }`。

#### 11.4.7 `POST /api/knowledge/search`

- 请求：`query`（≤200）、`filters{moduleId,pageId,metricCodes,sensitivity,status,chunkTypes,docType,tags,ownerId}`、`page`、`pageSize`（默认 12，上限 50）；`topK` 仅为 `pageSize` 的兼容别名。
- 默认密级 `["public","internal"]`，**`confidential` 默认排除**；显式传 `sensitivity` 时按传入值过滤。P0 未接 ACL，前端**不要**在普通检索界面提供 `confidential` 选项。
- 默认状态 `["active"]`；显式传 `status` 可查 `draft` / `archived`。
- 响应：`{ query, mode, total, list, citations, fallback }`；`citations` 与 `list` 一一对应。
- `list` 项：`chunkId`、`documentId`、`documentCode`、`documentTitle`、`version`、`chunkNo`、`chunkType`、`headingPath`、`snippet`（纯文本 ≤300 字，超长加 `…`）、`highlights`（≤10 个命中词，纯文本，**不是 HTML**）、`textLen`、`metricCodes`、`sensitivity`、`score`。
- `score` 是 MySQL FULLTEXT 相关度，**不是 0–1 归一化值**，前端只用于排序，不要展示百分比。
- `fallback=true` 当且仅当 `total === 0`；P0 不做二次召回，前端提示「放宽筛选 / 换个说法」即可。
- 不支持时间范围过滤（P0）。
- `mode` 只支持 `keyword`，其他值返回 1001。

#### 11.4.8 指标维护

- `POST /metrics/list`：`{ page, pageSize, keyword, moduleId, status, calcMode }`；返回 `MetricVO`（`id`、`code`、`name`、`definition`、`unit`、`calcMode`、`formulaRef`、`granularity`、`dimensions`、`moduleId`、`ownerId`、`ownerName`、`status`、时间）。**不返回 `moduleName`**。
- `POST /metrics/create`：owner 取登录用户；返回**完整 `MetricVO`**（含 `id`），不是 `{ id }`。
- `POST /metrics/update`：
  - `code` 不可变，传不同值返回 **1001**（已按前端要求从 1200 调整为 1001）。
  - **除 `status` 外是整体更新**：未传的 `name`/`definition`/`unit`/`calcMode`/`formulaRef`/`granularity`/`dimensions`/`moduleId` 会被清空或回落默认值，前端编辑表单应提交完整字段。`status` 不传则保持原值。
- `GET /metrics/detail?id=`：返回 `MetricDetailVO`（`MetricVO` + `dataSources: MetricDataSourceVO[]`）。
- `POST /metrics/delete`：软删指标，并级联软删「指标↔数据源」绑定；**不级联**文档↔指标关联（反向查询 `stale=true`），不返回 1102。
- `formulaRef` 是纯文本（≤5000），不是对象；`dimensions` 是自由字符串数组；`code` 唯一，库内统一大写，规则 `[A-Z0-9_-]{1,64}`。

#### 11.4.9 关联（links）

三个写接口统一约定：

- `action` 缺省为 **`bind`**（原文档要求 action 必填，现已放宽）。
- 重复关联按业务键 **upsert**，不返回 1101。
- `bind` 返回**完整关联 VO**（含 `id`）；`unbind` 返回 `null`。
- 需求↔页面 / 需求↔指标的关联类型字段：内部名 `relationType`，**同时接受前端契约的 `linkType` 别名**；两者都传以 `relationType` 为准。
- `pageVersion=null` 表示「页面本身 / 当前版本」；`pageVersion` 有值表示关联时的版本快照。
- `evidenceChunkId` 必须存在且**属于同一 `documentId`**，否则 1001 / 1100。
- 指标↔数据源：
  - `env` 缺省 `prod`，取值 `test` / `pre` / `prod`；同一 `(metricId, dataSourceId, env)` 唯一，多环境是多条记录。
  - `priority` 不要求唯一，越小越优先，缺省 0。
  - `fieldMappings` 是**新契约数组** `[{ sourcePath, metricField, transform? }]`，落库并在 detail / links 返回；旧 `fieldMapping` Map **保留兼容**，两者可同时返回。
  - `sourcePath` 相对 `contract.responseData`，数组语法建议 `list[].amount` / `total`；P0 只存储，不做字段存在性校验。
  - `dataSourceId` 不会在绑定时调用 free-page 校验（避免联调期强依赖），`links/list` 会尽力解析名称并标记 `stale`。

`POST /links/list`：

- 请求：`{ sourceType, sourceId, targetType?, linkType? }`。
- `sourceType` / `targetType`：`document` / `page` / `metric` / `dataSource`（大小写不敏感，`datasource` 也接受）。
- 方向：
  - `sourceType=document` → `page`（relationType）+ `metric`（relationType）。
  - `sourceType=page` → `document`（反向查询需求）。
  - `sourceType=metric` → `document` + `dataSource`（linkType=`uses`）。
  - `sourceType=dataSource` → `metric`（linkType=`uses`）。
- 返回 `{ list }`（**不分页**，单实体关联量小）；项字段：`id`、`sourceType`、`sourceId`、`sourceName`、`targetType`、`targetId`、`targetName`、`linkType`、`evidenceChunkId`、`env`、`priority`、`fieldMappings`、`stale`、`createdAt`。
- 排序 `createdAt desc`。
- `stale=true` 的判定：目标记录在知识库内不存在（文档/指标已删），或 free-page 无法解析页面/数据源（已删 / 服务不可达）。**free-page 抖动也会短暂置 stale**，前端展示为「可能失效」并允许解除，不要据此自动删数据。

`POST /links/delete`：

- 请求 `{ id }`；按 id 依次匹配「页面关联 / 指标关联 / 指标数据源绑定」，删除命中项；都不存在返回 1100。
- 响应 `null`。

#### 11.4.10 新增查询接口

| 接口                       | 请求                                       | 响应                                   | 限制                                                                               |
| -------------------------- | ------------------------------------------ | -------------------------------------- | ---------------------------------------------------------------------------------- |
| `POST /documents/chunks`   | `{ documentId, version?, page, pageSize }` | `{ list: ChunkVO[], total }`           | `version` 缺省当前版本；`pageSize` 1–200，默认 20；返回**全文**，`truncated=false` |
| `POST /documents/versions` | `{ documentId, page, pageSize }`           | `{ list: DocumentVersionVO[], total }` | `pageSize` 1–100，默认 20；`version desc`                                          |
| `POST /links/list`         | 见上                                       | `{ list: LinkItemVO[] }`               | 不分页                                                                             |
| `POST /links/delete`       | `{ id }`                                   | `null`                                 | —                                                                                  |
| `GET /metrics/detail?id=`  | query `id`                                 | `MetricDetailVO`                       | —                                                                                  |

`ChunkVO`：`id`、`chunkNo`、`chunkType`、`headingPath`、`text`、`textLen`、`truncated`、`metricCodes`、`embeddingStatus`。

#### 11.4.11 数据源 `contract`

- `pg_data_source` 新增可空 JSON 列 `contract`；**`GET /api/dataSources/detail` 返回，`POST /api/dataSources/list` 不返回**。
- **后端不解析 `contract`**：任意 JSON 原样存取，不做结构校验、不裁剪字段。前端现有 `ApiContract`
  （`{ requestParams, requestBody, responseData, responseIsArray, pagination }`）可直接提交，不需要转换。
- 写入：`POST /api/dataSources/create` / `update` 都接受 `contract`；`update` 仅在传非 `null` 时覆盖，
  P0 不支持清空（需要时再加显式标记）。
- 结构与填充责任：由 admin 数据源表单决定并提交；后端不做样本推断（如有需要列入 P1）。
- 示例（仅示意，字段名以你的 `ApiContract` 为准）：

```jsonc
{
  "requestParams": [{ "name": "month", "type": "string" }],
  "requestBody": [],
  "responseData": [{ "name": "amount", "type": "number", "label": "电量" }],
  "responseIsArray": true,
  "pagination": null
}
```

- 迁移：`sql/V9__contract_fields.sql`；**已有数据卷不会自动执行**，需手工：

```bash
docker exec -i free-mysql mysql -uroot -proot < sql/V9__contract_fields.sql
```

### 11.5 依赖的既有接口确认

| 接口                                    | 结论                                                                                                                                                                                                                                                                                                                                   |
| --------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `POST /api/components/list`             | `status` 同时接受 **字符串与数字**：`draft`/`published`/`offline`/`deprecated` 或 `0`–`3`，映射 0/1/2/3。**传 `"published"` 是有效的**；若实测被忽略，检查是否放在 body 的 `status` 字段、以及服务是否为最新构建。另新增可选 `includeSchema`（1=返回 system/business 描述符，0/不传=不返回），**编辑器面板不需要传**，仅知识域同步使用 |
| `GET /api/components/detail?id=`        | 返回完整 `schema`；`icon` 已在列表返回                                                                                                                                                                                                                                                                                                 |
| `POST /api/modules/list`                | 无请求体，返回全量                                                                                                                                                                                                                                                                                                                     |
| `POST /api/users/list`                  | 目前**没有按权限过滤**（`@RequirePerm` 全仓未启用），仅要求登录态                                                                                                                                                                                                                                                                      |
| `POST /api/pages/list`                  | 支持 `keyword`（按名称）与 `moduleId`；返回 `PageMetaVO`，含 `id`、`name`、`moduleId`、`moduleName`                                                                                                                                                                                                                                    |
| `POST /api/dataSources/list` + `detail` | list **不返回** `contract`；detail **返回** `contract`（V9 之后）                                                                                                                                                                                                                                                                      |

### 11.6 P1 契约（接受，按此冻结）

- `POST /api/ai/page/plan`：同步 JSON，响应 `{ planId, plan, citations }`，结构与前端 §5.1 一致；`planId` 为字符串。
- `POST /api/ai/page/generate`：SSE，复用现有 `meta / delta / ping / done / error` 事件；**不新增 `validation` 事件**。
- 校验结果放在 `done.result.validation`：

```ts
interface ValidationResult {
  validated: boolean;
  errors: Array<{ code: string; path: string; elementId?: string; message: string }>;
  warnings: Array<{ code: string; path: string; elementId?: string; message: string }>;
  catalogCoverage?: 'high' | 'medium' | 'low';
}
```

- `done.result.validated=false` 时前端禁止保存（后端仍不强制，保存接口不校验业务结构）。
- `ChatContextDTO` 用 `@JsonAnySetter` 保留未知 context 字段，`schemaVersion` / `planId` 等**不会被裁剪**；但 free-ai 不持久化用户上传的输入 PageSchema。
- `/api/ai/page/*` 在 P1 实现；P0 前端仍可用现有 `/api/ai/chat/stream` + `page_generate` / `page_modify`。

### 11.7 部署与联调（对应 B1）

1. **构建并启动**（本地 IDE 或 compose）：

```bash
mvn clean package -DskipTests
docker compose up -d mysql mongodb redis nacos
docker compose up -d free-knowledge free-page free-system free-gateway
```

2. **导入 Nacos 配置**：`docs/nacos/free-knowledge.yml`（以及 `free-page.yml`、`free-system.yml`、`free-gateway.yml`）需在 Nacos 控制台按 namespace `1406c240-110c-4b5a-834b-91e9d1f18450` 导入；否则服务可能注册成功但配置缺省。
3. **确认路由**：网关 `RouteConfig` 已有 `/api/knowledge/** → lb://free-knowledge`；`free-knowledge` 在 Nacos 的服务名必须是 `free-knowledge`。
4. **鉴权**：`/api/knowledge/**` **不在白名单**，请求必须带 `Authorization: Bearer <accessToken>`。获取方式：

```bash
curl -s http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}'
```

> `admin/admin123` 是 `sql/V1__init_system.sql` 的开发种子账号，**生产必须改密**。

5. **冒烟**：

```bash
curl -s http://localhost:8080/api/knowledge/documents/list \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"page":1,"pageSize":10}'
```

6. **不要直连 8084 联调**：compose 中业务服务只 `expose`，不发布到宿主机；直连会绕过网关鉴权，也与线上拓扑不一致。若本地 IDE 启动 free-knowledge，仍需从网关 8080 访问。
7. 若仍 404：依次检查 `docker compose ps`（free-knowledge 是否 Up）、Nacos 服务列表、网关日志中 `lb://free-knowledge` 解析、以及请求路径是否误写成 `/api/knowledge`（缺少资源段）。

### 11.8 前端文档建议修订处

| 位置      | 前端原文                              | 后端最终结论                                                                                  |
| --------- | ------------------------------------- | --------------------------------------------------------------------------------------------- |
| §3        | `chunkType` 含 `design` / `other`     | 实际为 `requirement/metric_def/acceptance/table/narrative`                                    |
| §3        | `ingestStatus` 含 `embedded`          | P0 只有 `pending/chunked/failed`；`embeddingStatus` 另有枚举                                  |
| §3        | `docType` 是否含 `acceptance` / `api` | 不含                                                                                          |
| §4.9      | data-source `env` 含 `dev`            | 只接受 `test/pre/prod`；`dev` 不入库                                                          |
| §4.9      | bind 用 `linkType`                    | 后端接受 `linkType` 别名（内部字段 `relationType`），可继续用                                 |
| §4.9      | bind 响应 `{ id }`                    | 返回完整关联 VO                                                                               |
| §4.11     | `status="published"` 被忽略           | 实际有效，映射为 1；请检查 body 字段与服务版本                                                |
| §6 / §9.6 | `validation` 事件                     | 采用 `done.result.validation`，不新增事件                                                     |
| §7 Q9     | 预览需登录                            | `/api/pages/detail` 需登录；`/api/pages/published?env=dev` 仍匿名（开发预览妥协，见安全边界） |
| §8.1      | 准备「失败场景（切块失败 / 5000）」   | 切块失败返回业务错误并写 `ingestStatus=failed` + `errorMessage`，不是 5000                    |

### 11.9 本次后端改动清单

- `free-knowledge`
  - 文档：`documents/chunks`、`documents/versions`；`detail` 增加嵌套 `currentVersion`、`charCount`、`ingestStatus`、`errorMessage`、预览 `truncated`；list 增加 `tag` / `ownerId`。
  - 检索：`page/pageSize`、`filters.docType/tags/ownerId`、`list/total/fallback/highlights`；`topK` 兼容。
  - 关联：新增 `links/list`、`links/delete`；`action` 缺省 `bind`；`linkType` 别名；`fieldMappings` 数组；返回 `sourceName/targetName/stale`。
  - 指标：code 变更返回 1001；`draft` 状态；更新语义确认为「整体更新（status 除外）」。
  - 数据源：新增 `DataSourceMetaClient`（只读调用 free-page detail）。
- `free-page`
  - `pg_data_source.contract`：实体 / DTO / VO / 详情返回；列表不返回。
  - `POST /api/components/list` 新增可选 `includeSchema`（返回 system/business 描述符）。
- `sql/V9__contract_fields.sql`：`pg_data_source.contract`、`rq_metric_datasource.field_mappings`。

### 11.10 组件机器可读契约（2026-11-04 追加）

前端在 §4.11 问过「组件 props/events 契约能否后端提供」。结论：**描述符仍是唯一事实源，契约由知识域派生，不改编辑器面板契约。**

- `free-page` 不新增契约字段，`component_schemas.schema`（`attrs/config/events/slots`）原样保留；
- `POST /api/components/list` 新增 `includeSchema`（可选，1/0），只有知识域同步会传；
- `free-knowledge` 新增派生逻辑：`POST /api/knowledge/components/sync` 拉取描述符后写入
  `rq_component_capability.contract`，返回 `{fetched, created, updated, skipped, withContract, syncedAt}`；
- `POST /api/knowledge/components/list` 不返回契约明细；`GET /api/knowledge/components/detail?type=`
  返回完整契约。

**契约结构**（`detail` 响应，扁平字段；存储上是同一列 JSON）：

```jsonc
{
  "type": "Segmented",
  "propsSchema": {
    "size": {
      "path": ["size"],
      "type": "string",
      "control": "Select",
      "label": "尺寸",
      "group": "基础配置",
      "enum": ["", "small", "large"],
      "default": "",
    },
    "formItem.name": {
      "path": ["formItem", "name"],
      "type": "string",
      "control": "FieldNameSelect",
      "label": "字段",
      "group": "标签配置",
      "opaque": true,
    },
  },
  "eventsSchema": { "onChange": { "name": "值变更事件" } },
  "slotsSchema": null,
  "bindingSchema": {
    "dataSource": { "fields": ["dataField"], "fieldSource": "contract.responseData" },
  },
  "styleDefaults": { "width": "250px" },
  "examples": null,
  "schemaSource": "derived",
  "confidence": 0.3,
}
```

字段约定：

| 字段                 | 说明                                                                               |
| -------------------- | ---------------------------------------------------------------------------------- |
| `propsSchema` 的 key | 点分路径，兼容描述符里 `name: ['formWrap','size']` 的嵌套写法；`path` 保留原始数组 |
| `type`               | `string/boolean/number/array/object/unknown`；`unknown` 时不参与类型校验           |
| `control`            | 原始控件类型或 `rendererName`                                                      |
| `enum`               | 仅 `Select` 等有 `options` 的控件返回                                              |
| `default`            | 来自 `config.props`，可直接套用                                                    |
| `binding`            | `true` 表示该属性接数据源返回字段（`ResponseFieldSelect` / `ConfigFieldEditor`）   |
| `opaque`             | 自定义编辑器且内部结构未知；校验只告警                                             |
| `schemaSource`       | `derived`（自动派生，confidence 0.3）/ `registry` / `manual`；后两者 sync 不覆盖   |
| `examples`           | P0 派生不出来，恒为 `null`，等 registry 导入                                       |

**对前端的影响**：

- 编辑器面板、bootstrap 的 `componentConfigs`、组件 CRUD 全部不变；`includeSchema` 不传即可；
- 若已有代码读过 `/api/knowledge/components/detail` 的 `defaultProps` 字段，**该字段已移除**，改用
  `propsSchema[*].default`（该接口此前无前端消费，若未接入则无需处理）；
- 组件能力是知识域接口，走网关 `/api/knowledge/**`，需要登录态。

**已有数据库迁移**（V8 建表语句已同步，老库手工执行一次）：

```sql
ALTER TABLE free_knowledge.rq_component_capability
  DROP COLUMN props_schema,
  DROP COLUMN events_schema,
  DROP COLUMN slots_schema,
  DROP COLUMN binding_schema,
  DROP COLUMN default_props,
  DROP COLUMN examples,
  ADD COLUMN contract JSON DEFAULT NULL AFTER use_when;
```

> 这几列此前从未写入，删除无数据损失。部署顺序：**先升级 free-page（支持 `includeSchema`），再升级
> free-knowledge**；反过来只会刷新元数据，契约保持旧值。

---

## 12. 前端复核（2026-11-04 实测）

> 以下基于测试网关 `192.168.9.147:8080` 的只读请求（`pageSize: 1`）。§11 与本节冲突处，以实测为准。

### 12.1 已验证

| 项                              | 结果                                                                                                                                  |
| ------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------- |
| 知识服务                        | 已上线；匿名 `documents/list` 返回 `1002`，带登录态返回 `code=0`                                                                      |
| `documents/list`                | 字段与 §11.4.1 一致；无 `moduleName`，有 `sourceType` / `errorMessage` / `ownerName`                                                  |
| `documents/detail`              | 含 `currentVersion` / `versions` / `chunks` / `pageLinks` / `metricLinks`；`currentVersion` 用 `operator`，不是 `operatorName`        |
| `documents/chunks` / `versions` | 可用，字段与 §11.4.10 一致                                                                                                            |
| `search`                        | 返回 `{ query, mode, total, list, citations, fallback }`；`list` 字段与 §11.4.7 一致；`score` 为全文相关度（实测约 0.19），不是百分比 |
| `metrics/list`                  | 字段与 §11.4.8 一致，无 `moduleName`                                                                                                  |
| `links/list`                    | 可用；指标→文档、指标→数据源两个方向都返回 `sourceName` / `targetName` / `stale`                                                      |
| 组件状态                        | `status=published` 与 `status=1` 都返回 54 条，字符串映射成立；`includeSchema=1` 返回完整 `schema`                                    |
| 开发预览                        | `GET /pages/published?id=&env=dev` **匿名可读**，与 §11.8 一致；§5.4 / §7 Q9 的「需登录」判断作废                                     |
| 数据源 `contract`               | `dataSources/detail` 返回 `contract` 键，但当前 2 个数据源均为 `null`                                                                 |

### 12.2 仍需后端处理

1. **数据源契约的落库与填充（P0 字段映射的唯一阻塞）**
   - 现状：`pg_data_source.contract` 全为 `null`，admin 又没有契约编辑入口，字段选择器没有字段树可选。
   - 结构不一致：前端现有 `ApiContract` 是 `{ requestParams, requestBody, responseData: ContractField[], responseIsArray, pagination }`；§11.4.11 建议的是 `{ request: { params, body }, responseData: { type, items }, samples }`。两者不能直接互读。
   - 建议：后端按前端 `ApiContract` **原样存取**（P0 不校验），或明确给出双向转换规则；并确定谁负责填充（admin 数据源表单加契约编辑 / 样本推断 / 导入时带 `contract`）。
2. **详情内嵌关联与 `links/list` 结构不一致**：`pageLinks` 没有 `pageName`，且字段名是 `relationType`；`links/list` 有 `targetName` 且用 `linkType`。前端关联面板统一走 `links/list`，`detail` 内嵌只用于计数；若后端愿意补 `pageName` 可以省一次请求。
3. **`relationType` / `linkType` 双名**：detail 返回 `relationType`，`links/list` 返回 `linkType`。前端会在 api 边界统一成 `linkType`；请确认写接口持续接受 `linkType` 别名。
4. **`metrics/update` 是整体更新（`status` 除外）**：未传字段会被清空/回落默认。前端编辑表单会提交完整字段；请对 `name` / `code` 等必填项做校验，避免误清后落库。
5. **`documents/update` 不能改回全局**：`moduleId: null` = 不修改，P0 没有「清除模块」写法。前端暂不提供该操作；若产品需要，请加显式标记（如 `moduleIdSet: true`）。
6. **`stale` 的展示语义**：实测种子数据里的指标→数据源绑定指向不存在的 `9001`，`stale=true` 正确。后端说明 free-page 抖动也会短暂置 stale；前端统一展示「可能失效」、允许解除、不自动删除。若能把「目标不存在」与「服务暂不可达」分开，体验会更好。
7. **`search.citations` 缺少摘要**：当前只有 `chunkId, documentId, documentTitle, version, headingPath, score`。检索页若要用引用摘要，请补 `snippet`，或前端统一用 `list`。
8. **P1 接口尚未实现**：`/api/ai/page/plan` 与 `/api/ai/page/generate` 按 §11.6 冻结，但 P1 才上线；在接口可用前，前端只能做 Plan UI + mock，联调仍走现有 `/api/ai/chat/stream`。

### 12.3 已修正的前端结论

- `status="published"` **有效**（映射为 1）；§4.11 / §6 的「被忽略」判断作废，实测 `published` 与 `1` 均返回 54 条。
- `GET /pages/published?env=dev` **匿名可读**；§5.4 / §7 Q9 的「需登录」判断作废。仓库 `CLAUDE.md` 中「env=dev 需登录态」的同一描述也需要改。
- `env` 只接受 `test` / `pre` / `prod`；§4.9 中的 `dev` 作废。
- `chunkType` 最终值、`ingestStatus` 无 `embedded`、`metric.status` 默认 `active` 等，按 §11.3 执行。

### 12.4 对前端实现的影响

- API 类型按 §11 建；`moduleName` 用 `POST /api/modules/list` 建映射；当前版本文档的操作人字段是 `operator`。
- 字段映射选择器**暂缓**，等 `contract` 的落库结构与填充方式确定后再做。
- 指标编辑表单提交**全量字段**；文档编辑只提交元数据，改正文走 `documents/import` 追加版本。
- 检索高亮需合并重叠词（最长优先），避免 `中长期` / `中长` / `长期` 嵌套 `<mark>`。
- P1 先做 Plan 评审 UI 与 mock；等 `/api/ai/page/*` 上线后接 SSE。

---

## 13. 后端对 §12 复核的答复（2026-11-04）

> 本次只改 `free-knowledge`，构建通过；接口路径与信封不变。

### 13.1 逐条结论

| §12.2 项                          | 结论                                                                                                    | 前端用法                                                                 |
| --------------------------------- | ------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------ |
| 1 数据源契约结构 / 填充           | **后端不解析 `contract`**，任意 JSON 原样存取；前端 `ApiContract` 直接提交，不做转换。§11.4.11 示例已按你的结构改写 | admin 数据源表单提交 `contract`；`create` / `update` 都接受；detail 返回 |
| 2 detail 的 `pageLinks` 缺名称    | **已补** `pageName`、`stale`、`staleReason`（字段名仍是 `relationType`）                                | 关联面板继续用 `links/list`；detail 内嵌可直接展示名称，省一次请求       |
| 3 `relationType` / `linkType` 双名 | 不变。写接口与 `links/list` 过滤**持续接受 `linkType` 别名**，内部 `relationType` 优先                  | 前端在 api 边界统一成 `linkType` 即可                                    |
| 4 `metrics/update` 必填校验        | 已是 `@Valid` + `@NotBlank`：缺 `code` / `name` 返回 **1001**，不会静默清空                             | 编辑表单提交全量字段                                                     |
| 5 `documents/update` 改回全局      | P0 无「清除模块」写法；`moduleId: null` = 不修改。需要时再加 `moduleIdSet`，当前前端不提供该操作       | —                                                                        |
| 6 `stale` 语义                     | **已补 `staleReason`**：`missing`（目标确认不存在）/ `unreachable`（free-page 暂时不可达）              | 只有 `missing` 可提示「已失效」；`unreachable` 展示「可能失效」，不自动删 |
| 7 `search.citations` 缺摘要        | **已补 `snippet`**（纯文本 ≤300 字，与 `list[].snippet` 规则一致）                                      | 引用可直接展示摘要                                                       |
| 8 P1 接口                          | 按 §11.6 冻结，P1 实现；P0 继续用 `/api/ai/chat/stream`                                                 | Plan UI 可先做 mock                                                      |

### 13.2 数据源契约（对应 §12.2.1）

- `contract` 在 `pg_data_source` 是 **JSON 不透明列**：后端不校验、不裁剪、不做双向转换。
  因此不存在「§11.4.11 结构」与「前端 `ApiContract`」互不兼容的问题——按你的结构存即可。
- 写入：`POST /api/dataSources/create` 与 `update` 都接受 `contract`；`update` 传非 `null` 才覆盖，
  P0 没有「清空契约」的显式写法。
- 读取：`GET /api/dataSources/detail` 返回 `contract`；`POST /api/dataSources/list` 不返回（避免列表膨胀）。
- 填充：由 admin 数据源表单提交，后端不做样本推断。若需要「按样本推断字段树」，列入 P1。
- `sourcePath`：P0 只存储、不校验存在性；语法由前端契约决定，建议冻结后统一
  （例如相对 `contract.responseData` 的 `amount` / `items[].amount`）。

### 13.3 `staleReason` 的判定

| 值            | 含义                                                       | 建议展示                     |
| ------------- | ---------------------------------------------------------- | ---------------------------- |
| `null`        | `stale=false`，目标可解析                                  | 正常                         |
| `missing`     | 目标确认不存在：文档 / 指标已删，或页面 / 数据源返回 1100  | 「已失效」，可解除关联       |
| `unreachable` | free-page 不可达 / 响应不可解析，目标是否存在未知          | 「暂时无法确认」，不要自动删 |

判定在 `free-knowledge` 内完成：业务错误（1100 / 空 page / 空 data）→ `missing`；网络与解析异常 →
`unreachable`。`links/list` 与 `documents/detail.pageLinks` 都返回该字段。

### 13.4 §12.3 关于 `CLAUDE.md` 的说明

仓库 `CLAUDE.md` 当前描述本来就是「`env=dev` **匿名**返回未发布工作副本」，与 §12.1 实测一致，
不需要修改；§5.4 / §7 Q9 的「需登录」以 §11.8 / §12.1 为准。

### 13.5 本次改动清单（仅 `free-knowledge`）

- `DocPageLinkVO`：新增 `pageName`、`stale`、`staleReason`。
- `LinkItemVO`：新增 `staleReason`。
- `CitationVO`：新增 `snippet`，`toCitation` 复用检索摘要规则。
- `PageMetaClient` / `DataSourceMetaClient`：新增 `resolve*`，返回
  `MetaResolution{value,status=OK|NOT_FOUND|UNAVAILABLE}`；原 `fetch*` 委托给它，行为不变。
- `DocLinkServiceImpl`：`links/list` 与 detail 的页面关联都带名称与失效原因。

---

## 14. P0 后端补齐（2026-11-05）

> 本次补完 P0 后端剩余四项缺口，并约定 `sys_menu.type`；构建与 `free-ai` 单测通过。

### 14.1 资源 code 唯一性

- `pg_data_source.code`、`pg_variable.code`、`pg_dict.dict_type` 统一规则：**未删除行内全局唯一**。
- 迁移：`sql/V10__resource_code_unique.sql`，函数唯一索引 `IF(deleted=0, key, NULL)`，
  软删后同名 code 可重建；脚本开头附重复检测 SQL，有结果时先清理再建索引。
- 服务层：`create` / `update` 先 `trim` 再预检查，重复返回 **1101**（`数据源编码已存在: xxx` /
  `变量编码已存在: xxx` / `字典类型已存在: xxx`）；并发穿透由唯一索引兜底，同样转 1101。
- 空编码在 `update` 返回 **1001**（`xxx 不能为空`），不会写入空串。

### 14.2 指标数据源 stale

`GET /api/knowledge/metrics/detail` 的 `dataSources[]` 与
`POST /api/knowledge/links/data-source` 的返回新增：

| 字段 | 说明 |
| --- | --- |
| `dataSourceName` | 从 free-page `GET /api/dataSources/detail` 实时回填；不可达时 `null` |
| `stale` | 绑定是否失效 |
| `staleReason` | `missing` 确认不存在 / `unreachable` free-page 暂时不可达；正常为 `null` |

`dataSourceCode` 仍优先用绑定时的快照；快照为空时用实时 code 兜底。前端展示规则同文档 / 页面关联。

### 14.3 任务查询

| 接口 | 说明 |
| --- | --- |
| `POST /api/knowledge/jobs/list` | body：`page?`、`pageSize?`(1–100)、`jobType?`、`status?`、`bizId?`、`moduleId?`、`pageId?`、`userId?`；按创建时间倒序 |
| `GET /api/knowledge/jobs/detail?id=` | 单条；不存在返回 1100 |

返回字段：`id/jobType/bizId/status/stage/userId/username/moduleId/pageId/inputRef/outputRef/
errorCode/errorMessage/attempts/tokenIn/tokenOut/latencyMs/startedAt/finishedAt/createdAt`。
P0 的导入 / 重建 / 页面索引是同步执行，任务行仍会落库；`queued/waiting_confirm` 等状态留给 P1 异步任务。

### 14.4 free-ai 自动补齐组件目录

- 页面场景（`page_generate` / `page_modify`）在前端未传 `context.componentCatalog`
  （null / 空数组 / 空对象）时，后端从 free-knowledge `POST /api/knowledge/components/list`
  拉取并注入上下文；前端已传则原样尊重，不会被覆盖。
- 注入的是紧凑目录：`[{type,name,group,source,desc,useWhen,childTypes}]`，**不含 props 契约**；
  需要契约时仍走 `components/detail`。
- 降级：知识域不可达 / 返回业务错误时保持「无目录」继续生成；成功缓存 5 分钟、失败负缓存 30 秒。
  配置 `ai.knowledge.*`，两处 yml 都要同步。

### 14.5 菜单类型（free-system）

- `sys_menu.type` 改为字符串枚举：`catalog` 目录 / `menu` 菜单 / `button` 按钮。
- 新建缺省 `menu`；请求仍兼容旧值 `1`（menu）/ `2`（button），**响应一律返回字符串**。
- 迁移：`sql/V11__menu_type_enum.sql`；旧 `type=1` 且有子节点的记录升级为 `catalog`。
- 前端菜单管理表单的 `type` 选项请改为 `catalog / menu / button`；路由菜单用 `menu`，
  分组用 `catalog`，权限点用 `button`。

### 14.6 已有数据卷的执行顺序

```bash
docker exec -i free-mysql mysql -uroot -proot < sql/V8__init_knowledge.sql
docker exec -i free-mysql mysql -uroot -proot < sql/V9__contract_fields.sql
docker exec -i free-mysql mysql -uroot -proot < sql/V10__resource_code_unique.sql
docker exec -i free-mysql mysql -uroot -proot < sql/V11__menu_type_enum.sql
```

V10 若报告 `Duplicate entry`，先按脚本顶部的检测 SQL 清理重复 code 后重跑。
