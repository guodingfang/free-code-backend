# 需求文档与 AI 动态搭建：前端准备与待确认清单（知识管理 & 生成）

> 状态：**待前端确认（组件侧已就绪）**
> 范围：**P0 知识管理界面**、P1 Plan 评审与生成接入；组件侧状态见 §1.1
> 不在本文范围：组件管理页 / 面板的具体改动（见 [`前端对接-本轮改动清单.md`](./前端对接-本轮改动清单.md)）
> 对应设计：`docs/需求文档与AI动态搭建-架构选型分析.md`、`docs/需求文档与AI动态搭建-电力交易中长期分析示例.md`
> 最后更新：2026-11-04

---

## 1. 结论先行

- **先做 P0 知识管理界面**：文档导入、检索、需求↔页面/指标/数据源关联、指标维护。
- **再做 P1**：Plan 评审、SSE 生成、校验展示、预览保存。
- **组件侧已就绪**：统一组件表 + 批量导入 + 54 个 system 组件描述符已入库，前端不需要再提供组件数据结构，也不阻塞 P0/P1。
- P0 中「需求」不单独建表，**等同于 `docType=requirement` 的文档**；关联表以 `documentId` 为准。

### 1.1 组件侧现状（2026-11-04，已完成）

后端组件资产与描述符已就绪，**组件契约不再需要前端单独交付**：

| 项 | 状态 |
| --- | --- |
| 统一组件表 `pg_component` | ✅ 55 个组件（54 system + 1 composite），含 `type` / `groupName` / `icon` / `sort` / `childTypes` |
| system 描述符 | ✅ 54/54 已入库（Mongo `component_schemas`：`attrs` / `config` / `events` / `slots`），`GET /api/components/detail?id=` 懒加载 |
| composite 结构 | ✅ 1/1 已入库（Mongo `component_contents`） |
| 组件 CRUD / 导入 | ✅ `POST /api/components/` 下的 list / create / update / delete / import，`GET /detail` |
| 编辑器面板 | ✅ bootstrap `componentConfigs` 含 `category` / `groupName` / `icon` / `defaultConfig` |

前端对齐要点：

- 新建 / 更新走 `/api/components/create` 与 `/api/components/update`，`code` 创建后不可改、类别不可转换；
- 列表支持 `type`（system/composite/business）、`groupName`、`status`、`keyword` 筛选；
- 组件管理页的字段、路径与 TS 类型变化见 [`前端对接-本轮改动清单.md`](./前端对接-本轮改动清单.md)。

后端剩余（**不阻塞前端**，P1 规划上线前完成）：

- `GET /api/components/catalog?moduleId=&withSchema=` 精简目录尚未实现；当前 Plan UI 先用 `POST /api/components/list` + `GET /api/components/detail?id=`；
- 从 `schema.attrs` 读时派生 `propsSchema` / `semanticDesc` / `useWhen`；
- free-knowledge 就绪后同步 `rq_component_capability`。

---

## 2. P0 知识管理界面

### 2.1 页面与功能

| 页面 | 功能 | 依赖接口 |
| --- | --- | --- |
| 文档列表 | 分页、模块/类型/状态筛选、关键词 | `POST /api/knowledge/documents/list` |
| 文档导入 | 粘贴 Markdown、标题、模块、标签、密级 | `POST /api/knowledge/documents/import` |
| 文档详情 | 元数据、版本、切块预览、入库状态、重建索引、关联列表 | `GET /api/knowledge/documents/detail?id=`、`POST /reindex` |
| 检索页 | query + 过滤，展示 chunk、标题路径、摘要、引用 | `POST /api/knowledge/search` |
| 关联编辑 | 需求↔页面、需求↔指标、指标↔数据源 + 字段映射 | `POST /api/knowledge/links/*` |
| 指标维护 | code、名称、口径、单位、粒度、维度、`calcMode` | `POST /api/knowledge/metrics/*` |

### 2.2 文档导入

P0 只做「粘贴 Markdown」，不做文件上传（PDF/Word 留 P2）。

表单字段：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `title` | 是 | 文档标题 |
| `moduleId` | 否 | 归属模块；为空表示全局 |
| `docType` | 是 | `requirement` / `design` / `metric` / `other` |
| `tags` | 否 | 字符串数组 |
| `sensitivity` | 是 | `public` / `internal` / `confidential`，默认 `internal` |
| `contentMd` | 是 | Markdown 原文 |

导入后展示：

- 解析结果：标题数、切块数、字符数；
- `ingestStatus`：`pending` → `chunked` → `embedded`（P1 才有 embedded）；
- 失败时展示 `errorMessage` 与「重试」按钮。

### 2.3 文档列表与详情

列表列：标题、模块、类型、状态（`draft/active/archived`）、密级、当前版本、切块数、更新时间、操作。

详情页需要展示：

- 元数据：code、owner、tags、createdAt/updatedAt；
- 版本列表：版本号、contentHash、字符数、标题数、`ingestStatus`、操作人、时间；
- 切块预览：`chunkNo`、`chunkType`、`headingPath`、文本摘要、`metricCodes`、`embeddingStatus`；
- 关联列表：关联页面、关联指标、证据 chunk；
- 操作：重建索引、归档、删除（软删）。

### 2.4 检索页

请求示例：

```json
{
  "query": "中长期分析",
  "filters": {
    "moduleId": "101",
    "docType": "requirement",
    "chunkTypes": ["metric_def", "requirement"],
    "tags": ["电力交易"]
  },
  "topK": 12
}
```

结果展示：

- 文档标题、版本、`headingPath`、`chunkType`、`score`、摘要；
- 命中的 query 词高亮；
- 「复制引用」（`chunkId + documentId + heading`）；
- 空结果时提示「已使用兜底检索」或「建议放宽过滤条件」；
- 支持按文档分组折叠，同一文档最多展示 3 个 chunk。

### 2.5 关联编辑

| 关联 | 交互 | 说明 |
| --- | --- | --- |
| 需求 ↔ 页面 | 搜索页面（名称/moduleId），选择关联类型 `implements/mentions/affects` | 可一对多；默认关联页面本身，可选版本 |
| 需求 ↔ 指标 | 搜索指标（code/name），选择 `defines/uses/acceptance`，可选证据 chunk | 证据 chunk 从检索结果带入 |
| 指标 ↔ 数据源 | 选择数据源、环境、优先级；字段映射从 `result` 结构选择 | **不允许手填字段名** |

关联列表需要双向可查：

- 文档详情 → 看关联页面/指标；
- 页面详情（后续）→ 看关联需求；
- 指标详情 → 看关联数据源与字段映射。

### 2.6 指标维护

字段：

| 字段 | 说明 |
| --- | --- |
| `code` / `name` | 唯一编码与名称 |
| `definition` | 口径描述 |
| `unit` | 单位，如 MWh、元/MWh、% |
| `granularity` | 日/月/年 |
| `dimensions` | 维度数组，如 `["month","tradeType","region"]` |
| `calcMode` | `remote` / `local` / `metric_service` |
| `formulaRef` | 公式文本或外部引用 |
| `moduleId` / `status` | 归属与状态 |

注意：

- `calcMode=local` 时公式**只读展示**，并提示「平台暂不执行公式」；
- 字段映射必须来自数据源 `result`，P0 只做静态校验；
- 指标 code 建议不可变，改名走新 code + 旧指标归档。

### 2.7 状态与错误

| 场景 | 展示 |
| --- | --- |
| 文档未切块 / 切块失败 | 状态标签 + 失败原因 + 重试 |
| 检索无结果 | 空态 + 放宽条件建议 + 是否走了兜底 |
| 关联页面/数据源已删除 | 「已失效」标签，允许解除关联 |
| 无权限 `1003` | 统一无权限页 |
| 服务异常 `5000` | 错误提示 + 重试 |

---

## 3. P0 接口速查

| 接口 | 方法 | 用途 |
| --- | --- | --- |
| `/api/knowledge/documents/list` | POST | 文档分页 |
| `/api/knowledge/documents/import` | POST | Markdown 导入 |
| `/api/knowledge/documents/detail` | GET | 文档详情（`?id=`） |
| `/api/knowledge/documents/update` | POST | 更新元数据 |
| `/api/knowledge/documents/delete` | POST | 软删 |
| `/api/knowledge/documents/reindex` | POST | 重建切块/索引 |
| `/api/knowledge/search` | POST | 关键词检索（P0），混合检索（P1） |
| `/api/knowledge/requirements/list` | POST | 需求列表（`docType=requirement` 的便捷接口） |
| `/api/knowledge/metrics/list` | POST | 指标分页 |
| `/api/knowledge/metrics/create` | POST | 新建指标 |
| `/api/knowledge/metrics/update` | POST | 更新指标 |
| `/api/knowledge/metrics/delete` | POST | 软删指标 |
| `/api/knowledge/links/page` | POST | 需求↔页面 |
| `/api/knowledge/links/metric` | POST | 需求↔指标 |
| `/api/knowledge/links/data-source` | POST | 指标↔数据源 + 字段映射 |

P1 规划 UI 需要的组件候选数据（当前可用）：

| 接口 | 方法 | 用途 |
| --- | --- | --- |
| `/api/components/list` | POST | 组件候选；请求体传 `type`（system / business）、`status=published`，按 `groupName` 分组 |
| `/api/components/detail` | GET | 选中组件后取整份 `schema`（`?id=`） |

> `GET /api/components/catalog?moduleId=&withSchema=` 是后端后续补充的精简目录接口；上线前用上面两个接口即可，契约不变。

约定不变：

- 只用 GET / POST，路径不带参数；
- 响应恒为 HTTP 200，读 body 的 `code`；
- `Long` 序列化为字符串；
- 时间格式 `yyyy-MM-dd HH:mm:ss`；
- 分页响应 `{ list, total }`。

---

## 4. P1：Plan 评审与生成接入

### 4.1 Plan 评审 UI

- Section 卡片：标题、目的、组件类型、布局、数据源、字段映射、指标、引用、置信度；
- 编辑（v1 只做四类）：新增/删除 section、调整顺序、更换组件类型、更换数据源；
- 更换组件类型时的候选来源：`POST /api/components/list`（请求体传 `type` 为 system / business、`status=published`）取目录，选中后 `GET /api/components/detail?id=` 取完整 `schema`；`catalog` 精简目录上线后再切换；
- **不做**：按 `propsSchema` 动态渲染完整属性表单，生成后进编辑器改更省事；
- 引用面板：点击 citation 展示文档标题、章节、摘要，可跳转文档详情；
- 风险/待确认项：`risks`、`openQuestions` 必须可见，确认前要求用户处理；
- 确认：携带 `planId` + 修改后的 plan 调生成；驳回：回到提示词。

### 4.2 SSE 生成接入

- 用 `fetch` + `ReadableStream`，禁止 `EventSource`（POST + Authorization）；
- 按 `Content-Type` 分流：`text/event-stream` 走流，`application/json` 读 `R`；
- **忽略未知事件名**；
- 处理 `error`：`code=1200`、`retryable=true`，不要当网络错误；
- 用 `AbortController` 支持取消；页面切走时 abort；
- 生成期间维护全局任务状态，避免重复点击。

事件：`meta`、`reasoning`、`delta`、`ping`、`validation`、`done`、`error`。

### 4.3 校验展示与保存

- 展示 `validation.errors[]`：`code`、`path`、`message`；
- `path` 能定位到元素时，点击跳转编辑器；
- `validated=false` 时允许手动修复或重新生成，**禁止直接保存**；
- `warnings` 可折叠，不阻断保存；
- 预览复用 `GET /api/pages/published?env=dev`；
- 保存走现有 `POST /api/pages/update`；生成后默认只保存草稿，**不自动发布**。

---

## 5. 需要前端确认的问题

### 5.1 必须拍板（影响 P0）

| 编号 | 问题 | 默认假设（未回复则按此执行） |
| --- | --- | --- |
| Q1 | 知识管理界面放在哪个应用？管理端、编辑器还是新应用？ | 管理端（admin） |
| Q2 | P0 文档导入是否接受「粘贴 Markdown」，文件上传后置？ | 接受，P0 不做文件上传 |
| Q3 | 文档/需求的可见范围 P0 怎么展示？ | 按模块 + owner 展示，ACL 留 P2 |
| Q4 | 检索结果是否需要关键词高亮、分页、导出？ | 需要高亮与分页；导出后置 |
| Q5 | 需求↔页面是否允许一对多？关联页面还是页面版本？ | 允许一对多；默认关联页面，可选版本 |
| Q6 | 指标↔数据源的字段映射是否必须从 `result` 选择？ | 必须，禁止手填 |
| Q7 | PageSchema 能否新增 `schemaVersion` / `planId`？ | 可以；旧数据视为 `1.0` |
| Q8 | 编辑器保存是否支持无 `pageId` 创建？ | 支持；不支持则前端先生成临时 id |

### 5.2 P1 再确认

| 编号 | 问题 | 默认假设 |
| --- | --- | --- |
| Q9 | 草稿预览是否接受 `GET /api/pages/published?env=dev` 匿名读取？ | 接受，仅开发环境 |
| Q10 | Plan 编辑粒度：只换组件/数据源，还是也改 props？ | v1 只做增删/排序/换组件/换数据源 |
| Q11 | 数据源执行是否完全由前端负责？凭据放哪？ | 前端执行，凭据不入页面；需要凭据的接口后续走代理 |
| Q12 | SSE 未知事件如何处理？是否支持取消/重试？ | 忽略未知事件；AbortController 取消，`retryable` 决定重试 |
| Q13 | 生成后是否自动发布？ | 不自动，只保存草稿 |

---

## 6. 验收清单

### P0

- [ ] 粘贴 Markdown 导入成功，展示切块数与入库状态；
- [ ] 搜「中长期」能在 5 分钟内命中对应章节，并展示标题路径与摘要；
- [ ] 模块/文档类型/标签过滤生效，空结果有兜底提示；
- [ ] 文档详情能看到版本、切块、入库状态；
- [ ] 能把文档关联到页面与指标；
- [ ] 能建立指标↔数据源，并从 `result` 选择字段映射；
- [ ] 关联失效、无权限、服务异常都有明确状态。

### P1

- [ ] Plan 评审页展示 sections、引用、风险、待确认项；
- [ ] Plan 可编辑：增删、排序、换组件、换数据源；
- [ ] 换组件时能从 `/api/components/list` 拉到真实组件目录，选中后能加载 `schema`；
- [ ] SSE 可取消、可重试，未知事件不报错；
- [ ] `validation` 可展示，`validated=false` 时禁止保存；
- [ ] 生成结果可预览、可保存，保存后索引重建。

---

## 7. 排期与依赖

| 阶段 | 前端工作 | 预估 | 依赖 |
| --- | --- | --- | --- |
| P0-1 | 文档列表 / 导入 / 详情 | 4–5 天 | `/api/knowledge/documents/**` |
| P0-2 | 检索页 + 引用复制 | 2–3 天 | `/api/knowledge/search` |
| P0-3 | 指标维护 + 字段映射选择器 | 3–4 天 | `/api/knowledge/metrics/**`、数据源 `result` |
| P0-4 | 关联编辑（页面/指标/数据源） | 3–4 天 | `/api/knowledge/links/**` |
| P0-5 | 类型、API client、mock、空态/错误态 | 2–3 天 | 契约冻结 |
| P1-1 | Plan 评审/编辑 UI | 1–1.5 周 | `/api/ai/page/plan` |
| P1-2 | SSE 生成接入 | 3–5 天 | `/api/ai/page/generate` |
| P1-3 | 校验展示 + 预览保存 | 3–5 天 | `validation` 事件 |

> 组件契约已完成，P1 不再依赖前端交付组件数据结构；仅 `catalog` 精简接口待后端补充，规划 UI 可先用 `/api/components/list` + `/detail`。

---

## 8. 风险

| 风险 | 说明 | 对策 |
| --- | --- | --- |
| 中文召回质量 | ngram 对长句、同义词召回有限 | 30 条评测集；P1 加向量；检索页展示兜底标记 |
| 大文档切块 | 单篇需求可能几百 KB | 切块上限、异步状态、失败重试 |
| 文档/页面漂移 | 需求更新、页面未改 | 版本 + hash；P2 漂移检测 |
| 权限与密级 | 知识库跨模块，P0 无 ACL | 先按模块/owner；`confidential` 默认不进检索结果 |
| 凭据泄露 | 数据源 `interceptors` 会随公开页面下发 | 凭据不入页面配置；需要凭据的接口走后端代理 |
| 关联失效 | 页面/数据源被删除 | 关联列表标「已失效」，允许解除 |

---

## 9. 附：导入与检索示例

### 9.1 文档导入

```json
{
  "title": "电力交易中长期分析需求",
  "moduleId": "101",
  "docType": "requirement",
  "tags": ["电力交易", "中长期"],
  "sensitivity": "internal",
  "contentMd": "# 电力交易中长期分析需求 v1.2\n\n## 2. 指标定义\n..."
}
```

响应：

```json
{
  "code": 0,
  "data": {
    "documentId": "501",
    "version": 1,
    "charCount": 1820,
    "headingCount": 6,
    "chunkCount": 12,
    "ingestStatus": "chunked"
  }
}
```

### 9.2 检索响应

```json
{
  "code": 0,
  "data": {
    "chunks": [
      {
        "chunkId": "7001",
        "documentId": "501",
        "title": "电力交易中长期分析需求",
        "version": 3,
        "headingPath": "2. 指标定义",
        "chunkType": "metric_def",
        "score": 0.91,
        "snippet": "M001 合约电量：当月已签中长期合约电量合计…",
        "metricCodes": ["M001", "M002"]
      }
    ],
    "total": 3,
    "fallback": false
  }
}
```
