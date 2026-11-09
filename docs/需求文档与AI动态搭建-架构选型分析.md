# 需求文档 → 页面 → 指标 → 数据源：AI 动态搭建的差距分析与落地路线

> 状态：**架构与选型分析 · 组件层已落地；知识层 P0 已完成；P1（向量检索 + 先规划后生成）已落地，剩余评测基线与 OpenAPI 重导**
> 涉及服务：新增 `free-knowledge`（8084），增量改动 `free-page` / `free-ai`
> 已确认前提：文档先以 **Markdown / 纯文本** 进入；AI 交互采用 **先规划、确认后再生成 PageSchema**；执行顺序：P0 知识底座 → P1 向量与规划 → P2 治理。
> 最后更新：2026-11-06（P1 落地状态更新；实现细节见 `P1知识向量与先规划后生成-设计方案.md`）

## Context

目标是把三类原本互不相干的数据连成一条可检索、可生成的链路：

1. **需求文档** ↔ **由它实现的页面**（页面 / 模块 / 版本 / 发布环境）；
2. **需求中的指标项** ↔ **提供指标的三方数据源**（含字段映射）；
3. 用户输入类似「中长期分析」时，AI 检索需求、已实现页面逻辑、指标与组件目录，**先产出页面规划**，确认后组装成完整 PageSchema 渲染。

当前仓库的 free-ai 只是一个「单轮、纯 JSON、看不到业务数据」的生成服务；free-page 有页面 / 组件 / 数据源元数据，但没有需求、指标、关联、检索、组件契约。**缺的不是一个 Agent 框架，而是 Agent 脚下的数据层与校验层。**

---

## 0. 结论先行

### 0.1 最短回答

要完成这条链路，当前项目缺 **3 层、8 项能力**（其中组件契约 ⑥ 已基本补齐，见 §0.3）：

| 层 | 缺什么 | 现状 | 后果 |
| --- | --- | --- | --- |
| **数据层** | ① 需求 / 文档版本 / 指标模型 | 文档 / 版本 / 切块（M1）与指标 / 指标-数据源映射（M3）均已落地 | 需求可导入、可切块；指标有数据源绑定 |
| | ② 需求↔页面、需求↔指标、指标↔数据源关联 | 三类关联表与 API 已落地（M3/M4） | 可回答「这个需求落在哪个页面、指标来自哪个接口」 |
| | ③ 页面逻辑的可检索索引 | `rq_page_index` + Mongo `rq_page_logic` 已落地（M4），发布后回调重建 | 「已实现页面逻辑」可按摘要 / 组件 / 接口 / 字典 / 变量检索 |
| **检索层** | ④ 文档入库 / 切块 / embedding 管道 | 无上传、无解析、无切块、无异步任务 | 知识库为空 |
| | ⑤ 向量 + 混合检索 | 无向量库、无 embedding 配置；Mongo community 无 Atlas Vector Search，Redis 是 plain 7 无 RediSearch | 只能 LIKE，语义召回不可用 |
| | ⑥ 组件机器可读契约 | `pg_component` 注册元数据（type/group/childTypes/icon）+ `schema_ref` 已齐；54 个 system 组件的完整描述符（attrs/config/events/slots）已入库；props/events/slots/binding 契约已由 sync 派生入库（`rq_component_capability.contract`）；仍缺 `semanticDesc`/`useWhen` 的人工语义与 catalog 精简目录 | 模型已能拿到真实组件目录、props 约束与绑定信息，组件选型仍依赖组件名称与描述 |
| **生成层** | ⑦ Agent 编排（先规划后生成） | 单轮 `ChatRequest`，无 `tools`，`delta.tool_calls` 被丢弃；MCP 仅是设计稿 | 不能先查再写，也不能分步规划 |
| | ⑧ 生成结果校验与修复 | `ResultParser` 只解析，恒 `validated=false` | 生成结果大量悬空引用/不存在的组件 |

> **顺序很重要**：先补 ①–⑥，再补 ⑦–⑧。直接上 Agent 只会把「检索不到 + 无法校验」放大。

### 0.2 关键决策

| 决策点 | 建议 |
| --- | --- |
| 新能力落点 | 新建 `free-knowledge`（8084，`com.free.knowledge`，库 `free_knowledge`） |
| LLM 调用方 | 仍由 `free-ai` 独占（密钥、SSE、配额、场景、prompt 都在这里） |
| 生成模式 | 服务端确定性检索 + 2 次结构化 LLM 调用（Plan → PageSchema），**v1 不做 MCP ReAct** |
| 文档存储 | 元数据/版本指针/chunk 文本进 MySQL；原始 Markdown 与解析块进 Mongo |
| 关键词检索 | MySQL 8 InnoDB FULLTEXT + `ngram` 解析器（中文可用，无需 ES） |
| 向量库 | **Qdrant**（P1 引入）；P0 可先只做关键词检索 |
| 组件契约 | **描述符已入库**：54 个 system 组件 + 1 个 composite 已有 Mongo 描述符/结构；剩余 catalog 精简目录与读时派生的 props 契约 |
| 校验 | free-ai 新增 `PageSchemaValidator`；`ResultParser` 保持只解析 |

### 0.3 进度快照（2026-11-04）

针对 §0.1 的 8 项能力，当前实际状态：

| # | 能力 | 状态 | 落地内容 / 剩余缺口 |
| --- | --- | --- | --- |
| ① | 组件注册元数据统一 | ✅ 完成 | `pg_component` 单表，`type=system/composite/business`，含 `groupName` / `icon` / `sort` / `childTypes`；`uk_code_active` 函数唯一索引已建 |
| ② | 组件描述符入库 | ✅ 完成（当前注册表） | 54 个 system 组件有 `schema_ref`，Mongo `component_schemas` 54 份，含 `attrs/config/events/slots`；1 个 composite 有 `content_ref`。当前库 55 个组件、54 个启用（system），覆盖率 100% |
| ③ | 组件导入 / CRUD | ✅ 完成 | `POST /api/components/import` 按 `code` upsert、整批同一事务；list / detail / create / update / delete 统一走 `/api/components/*` |
| ④ | 编辑器组件面板 | ✅ 完成 | bootstrap `componentConfigs` 含 `category` / `groupName` / `icon` / `defaultConfig`；整份描述符走详情接口懒加载 |
| ⑤ | catalog 精简目录 | ⬜ 待做 | `GET /api/components/catalog?moduleId=&withSchema=` 尚未实现，P1 规划阶段需要 |
| ⑥ | 机器可读契约派生 | ✅ 完成（派生） | `ComponentContractDeriver` 从 `schema.attrs/config/events/slots` 派生 `contract`（props/events/slots/binding/styleDefaults/examples），sync 时写入 `rq_component_capability.contract`；`responseData` 绑定、嵌套路径、Select 枚举、默认值已覆盖，未知编辑器标 `opaque`。`semanticDesc` / `useWhen` 仍取组件 `description`，待人工或 registry 补 |
| ⑦ | 组件能力同步 | ✅ 完成（元数据 + 契约） | `POST /api/knowledge/components/sync` 带 `includeSchema=1` 拉取已发布组件，upsert 到 `rq_component_capability` 并派生契约；`components/list` 不返回契约明细、`components/detail` 返回完整契约。`schema_source=registry/manual` 的契约不被覆盖 |
| ⑧ | 资源 code 唯一性 | 🟡 部分 | 当前重复 code = 0；`pg_component.code` 已有函数唯一索引；`pg_data_source.code` / `pg_variable.code` / `pg_dict.dict_type` 尚无 |
| ⑨ | 知识域 / 检索 / 规划 | 🟡 P0 服务端完成（M0–M4） | M0：模块（8084）、`free_knowledge` 库、网关路由、compose、Nacos；M1：Markdown 解析 / 切块 / `contentHash` 幂等 + `documents/*` + `requirements/list`；M2：`POST /knowledge/search`（ngram FULLTEXT + 结构化过滤 + 引用）；M3：指标 CRUD、指标↔数据源绑定；M4：文档↔页面 / 文档↔指标关联、页面索引（含 free-page 发布回调）、组件能力同步、`/internal/**` + `X-Internal-Token`（未配置时全拒）。5 个单测类通过；剩余 M5：联调收尾、OpenAPI、文档 |
| ⑩ | free-ai 规划场景 / 校验 | ⬜ 未开始 | 仍是 12 个单轮场景，无 `tools`、无 `KnowledgeClient`、`ResultParser` 恒 `validated=false` |

**结论**：组件侧与知识域 P0（M0–M4）均已就绪：文档可导入与关键词检索、指标可绑定数据源、需求可与页面 / 指标关联、页面逻辑可索引且发布后自动重建、组件目录可同步。下一步 M5 收尾（联调 / OpenAPI / 文档），随后进入 P1：embedding 探测、Qdrant 混合检索、Plan → 生成 → 校验；组件剩余的 catalog 与契约派生在 P1 规划场景上线前完成即可。

---

## 1. 现状盘点

### 1.1 可复用

- **free-page 资源域**：页面、版本、环境指针（`pg_page_env`）、模块、组件资产、组件配置、数据源、字典、变量、样式集；`GET /api/pages/published?env=` 聚合读取（`PagePublicServiceImpl`、`PageServiceImpl#getPublishedSchema`）。
- **模块级资源关联**：`pg_module_dict` / `pg_module_variable` / `pg_module_data_source`，是「页面 → 资源」的第一层桥梁。
- **free-ai 基础设施**：SSE、心跳、DeltaPacer、配额/流锁、Mongo 会话与 Plan 草稿、15 个场景、prompt 装配、`ResultParser`、`SceneRegistry` 可插拔场景。
- **MCP 设计稿**：`docs/MCP工具调用设计文档.md`，已设计好工具轮、SSE `tool` 事件、失败降级，可作为 P2 参考。
- **组件资产与描述符（已就绪）**：`pg_component` 统一注册元数据（`type` 类别 + `groupName` / `icon` / `sort` / `childTypes`，分页列表 `POST /api/components/list`）；54 个 system 组件的整份描述符存于 Mongo `component_schemas`，经 `GET /api/components/detail?id=` 懒加载；`POST /api/components/import` 支持按 `code` 批量 upsert。

### 1.2 明确的「不存在」

- 无 requirement / metric / tag / knowledge / embedding / vector / RAG / agent / planner / tool registry 代码。
- 无文件上传（`MultipartFile`）、无文档解析（Tika/POI/PDFBox）、无 MinIO/S3/GridFS。
- 无 Elasticsearch / Qdrant / Milvus / pgvector / Redis Stack。
- 无 Kafka/RabbitMQ；无 `@Scheduled`/`@Async`/任务表。
- 无跨资源统一搜索；各列表只有 `keyword LIKE`。
- free-ai 无 MySQL、无 LoadBalancer/Feign，**不能直接读业务库**。
- `pg_data_source.code`、`pg_variable.code`、`pg_dict.dict_type` 无唯一约束（`pg_component.code` 已有 `uk_code_active`；当前三类资源的重复 code 均为 0）。

---

## 2. 目标架构

```
管理端 / 用户
   │  (JWT, R 信封, 仅 GET/POST)
   ▼
free-gateway:8080
   ├── /api/ai/**         → free-ai (8083)        SSE / 规划 / 生成 / 校验
   ├── /api/knowledge/**  → free-knowledge (8084) 文档、指标、关联、检索
   └── /api/pages|modules|components|dataSources|dicts|variables|... → free-page (8082)

free-ai ──只读──► free-knowledge   (检索上下文、组件契约、页面摘要)
free-knowledge ──只读──► free-page (校验 pageId/dataSourceId；页面/组件目录同步)
free-page ──发布后回调──► free-knowledge (重建页面索引，失败 fail-open)

索引链路（无 MQ，先同步 + 任务表重试 + 定时对账）：
Markdown 导入 → 版本(Mongo) → 切块(MySQL) → embedding → Qdrant
页面发布/保存 → 页面逻辑快照(Mongo) + rq_page_index(MySQL) → embedding
组件注册表变更 → 组件能力物化表 → embedding
```

### 2.1 服务边界

| 方案 | 优点 | 缺点 | 结论 |
| --- | --- | --- | --- |
| 新建 `free-knowledge`（8084） | 知识域独立演进；free-ai 不碰业务库；检索与 CRUD 内聚 | 多一个模块、Nacos 配置、compose 服务、网关路由 | **推荐** |
| 塞进 free-page | 少一个服务，页面关联可本地 join | free-page 已经很重；发布/知识写操作互相影响 | 不推荐 |
| 塞进 free-ai | 少一跳 | 破坏 free-ai「无 MySQL」边界；检索与 SSE 生命周期耦合 | 不推荐 |

`free-knowledge` 只存知识域数据与派生索引；页面/数据源/组件仍是 free-page 的 source of truth。关联表存 id + 名称/版本快照，避免跨库 join。

存储分工：

```
free-page         MySQL free_page + Mongo free_page    页面/资源/组件配置
free-knowledge    MySQL free_knowledge + Mongo free_knowledge + Qdrant
free-ai           Mongo free_ai + Redis                会话/配额/场景
```

---

## 3. 数据模型

### 3.1 MySQL `free_knowledge`

所有表沿用雪花 `BIGINT id`、`deleted TINYINT`、`created_at/updated_at`。

| 表 | 关键字段 | 索引/约束 |
| --- | --- | --- |
| `rq_document` | code, title, doc_type(markdown/text), source_type(upload/manual/api), module_id, status(draft/active/archived), sensitivity, owner_id, tags JSON, current_version | `uk_code`, `idx_module_status`, `idx_owner` |
| `rq_document_version` | document_id, version, content_ref(Mongo), content_hash, char_count, heading_count, parser_version, ingest_status(pending/chunked/embedded/failed), operator_id | `uk_document_version`, `idx_hash`, `idx_ingest_status` |
| `rq_chunk` | document_id, version, chunk_no, chunk_type(requirement/metric_def/acceptance/table/narrative), heading_path, text, text_len, module_id, page_ids JSON, metric_codes JSON, tags JSON, content_hash, embedding_status, embedding_model/dim, vector_id | `FULLTEXT(heading_path,text) WITH PARSER ngram`, `idx_doc_version`, `idx_module`, `idx_embedding_status` |
| `rq_metric` | code, name, definition, unit, calc_formula, **calc_mode(remote/local/metric_service)**, **formula_ref**, **formula_version**, granularity, dimensions JSON, module_id, owner_id, status | `uk_metric_code`, `FULLTEXT(name,definition) WITH PARSER ngram`, `idx_module` |
| `rq_metric_datasource` | metric_id, data_source_id, data_source_code, **source_type(data_source/metric_api)**, **provider_id**, field_mapping JSON, env(test/pre/prod), priority, status | `uk_metric_ds_env`, `idx_ds` |
| `rq_doc_page_link` | document_id, doc_version, page_id, page_version, relation_type(implements/mentions/affects), confidence, source(manual/auto) | `uk_doc_page_rel`, `idx_page`, `idx_doc` |
| `rq_doc_metric_link` | document_id, doc_version, metric_id, relation_type(defines/uses/acceptance), evidence_chunk_id | `uk_doc_metric_rel`, `idx_metric`, `idx_chunk` |
| `rq_page_index` | page_id, page_name, module_id, published_version, schema_ref, schema_hash, summary, element_types JSON, api_codes JSON, dict_types JSON, variable_codes JSON, data_source_codes JSON, component_count, last_indexed_at | `uk_page`, `FULLTEXT(summary,page_name) WITH PARSER ngram`, `idx_module`, `idx_schema_hash` |
| `rq_component_capability` | type, name, group_name, source, semantic_desc, use_when, **contract JSON**（`{props,events,slots,binding,styleDefaults,examples}`）, child_types JSON, schema_version, schema_source, confidence, synced_at | `uk_type_active`, `FULLTEXT(name,semantic_desc,use_when) WITH PARSER ngram`, `idx_group` |
| `rq_job` | job_type(ingest/embed/page_index/plan/generate/repair), biz_id, status(queued/running/waiting_confirm/succeeded/failed), stage, user_id, module_id, page_id, input_ref, output_ref, error_code/msg, attempts, token_in/out, latency_ms, started_at/finished_at | `idx_type_status`, `idx_user_time` |
| `rq_plan` | job_id, plan_no, status(draft/confirmed/rejected), plan_ref(Mongo), schema_ref(Mongo), confirmed_by/at | `uk_job_plan`, `idx_status` |
| `rq_doc_acl`（P2） | document_id, subject_type(user/role/all), subject_id, permission | `uk_document_subject` |
| `rq_audit_log`（P2） | user_id, action, resource_type/id, detail JSON, request_id, ip | `idx_user_time`, `idx_resource`；只记 id/hash，不记正文 |

> `rq_chunk.text` 用 `MEDIUMTEXT`；MySQL `ngram_token_size` 默认 2，适合中文，无需改镜像。FULLTEXT 只做关键词召回，不追求 BM25 排名质量。

### 3.2 Mongo `free_knowledge`

- `rq_doc_contents`：`{documentId, version, format, rawText, blocks[{type,level,text,startLine,endLine}], outline[], contentHash, parserVersion, createdAt}`，唯一索引 `(documentId, version)`。原始 Markdown 不可变，避免 MySQL 大字段。
- `rq_page_logic`：`{pageId, version, schemaHash, summary, elements[{id,type,children}], apis, dicts, variables, bindings[], events, extractedAt}`，唯一索引 `(pageId, version, schemaHash)`。
- `ai_gen_plans`：`{jobId, planNo, plan(JSON), citations[], retrievalSnapshot{chunkIds,scores}, model, promptVersion, createdAt}`。
- `ai_page_drafts`：`{jobId, planId, schema(JSON), validation(JSON), schemaHash, createdAt, expiresAt}`，`expiresAt` TTL 30 天。

### 3.3 free-page 增量改动

1. **组件描述符（事实源：MySQL `pg_component` + MongoDB `component_schemas`；V6 起 `pg_component_config` 已并入）**：
   - system / business 组件把前端提供的整份 `*Schema.ts`（`attrs` / `config` / `events` / `slots`）存 Mongo `component_schemas`，`pg_component.schema_ref` 引用；composite 组件只存组合结构到 `component_contents`，`pg_component.content_ref` 引用；
   - 机器可读契约由 free-knowledge 从描述符派生后存 `rq_component_capability.contract`（见 §6.1）；描述符本身不扩展字段，仍是编辑器面板的事实源；
   - `pg_component.code` 是 PageSchema `elementsMap[*].type` 的**唯一注册键**（`uk_code_active` 函数唯一索引），系统 / 组合 / 业务组件都必须在其中有且仅有一行，用 `type` 区分类别；
   - 列表接口保持精简，整份描述符通过 `GET /api/components/detail?id=` 懒加载；知识域同步时用 `POST /api/components/list` 的 `includeSchema=1` 一次取回整页描述符（`includeSchema` 是 2026-11-04 新增的可选参数，编辑器不需要）；
   - 注册元数据已含 `groupName`（面板分组）与 `icon`（图标名 / URL，V7 新增），编辑器面板直接可用。
2. **组件批量导入（已实现，当前数据已齐）**：`POST /api/components/import`（`{items:[{code,name,type,groupName,icon,description,status,disabled,sort,version,childTypes,schema,content}]}`，按 `code` upsert：system/business 写 `component_schemas`，composite 写 `component_contents`），供前端一次性导出或管理端表单写入。**现状：54 个 system 组件已有描述符、1 个 composite 已有结构，当前注册表覆盖率 100%。**
3. **catalog 接口（待实现）**：`GET /api/components/catalog?moduleId=&withSchema=`，返回精简目录；只有 Plan 选中的组件才下发完整 `schema`（或从 `schema.attrs` 派生的 props 契约）。
4. **组件变更同步（待做）**：组件配置 / 资产变更后回调 free-knowledge `POST /internal/knowledge/components/index`，重建 `rq_component_capability`；失败只告警。P0 可先按需拉取 + 短缓存，P1 再改成回调 + 定时对账。**当前 free-knowledge 未建，暂不实现。**
5. **发布回调**：free-page 在 publish/deploy 事务提交后调用 free-knowledge `POST /internal/knowledge/pages/index`，失败只告警（fail-open）；提供手工重建接口。
6. **资源 code 唯一性**（P0 前置，🟡 部分完成）：先清洗重复，再加函数唯一索引（兼容软删）：
   ```sql
   ALTER TABLE pg_data_source
     ADD UNIQUE KEY uk_code_active ((IF(deleted = 0, code, NULL)));
   ```
   对 `pg_variable.code`、`pg_dict.dict_type`、`pg_component.code` 同理。**现状：三类资源重复 code 均为 0；`pg_component.code` 已有 `uk_code_active`，`pg_data_source` / `pg_variable` / `pg_dict` 的唯一索引仍待加。** 生成与校验优先用 id，code 只用于展示。
7. **内部只读接口**（不经网关）：`GET /internal/pages/{id}/summary?version=`、`GET /internal/catalog?moduleId=`。**待 free-knowledge 建立后实现。**

### 3.4 free-ai 增量改动

- 新增只读 `KnowledgeClient`（Nacos + LoadBalancer，2s 超时，失败降级为空上下文并 warning）；新增独立 `knowledgeWebClient`，**不能复用**带 LLM `Authorization` 的 `aiWebClient`。
- 新增场景：`page_plan`（结构化 JSON，非流式）、`page_generate_from_plan`（SSE）、`page_repair`（JSON Patch）。
- `ChatContextDTO` 增加 `planId`、`requirementIds`、`retrievalFilters`（保留 `@JsonAnySetter`）。
- `ParsedResult` / SSE 增加 `validation`；`ResultParser` 仍只解析。
- 同步修改 `free-ai/src/main/resources/application.yml` 与 `docs/nacos/free-ai.yml`。

### 3.5 接口清单（遵循 GET/POST、body 传参）

**free-knowledge（对外，需 JWT）**

| 接口 | 说明 |
| --- | --- |
| `POST /api/knowledge/documents/list` | 分页 + docType/moduleId/keyword/status |
| `POST /api/knowledge/documents` / `update` / `delete` / `GET detail?id=` | 文档 CRUD |
| `POST /api/knowledge/documents/import` | P0 用 JSON `{title, contentMd}` 粘贴导入；文件上传 P1 |
| `POST /api/knowledge/documents/reindex` | 重建指定版本的 chunks/embedding |
| `POST /api/knowledge/requirements/list|create|update|delete` | 需求 CRUD |
| `POST /api/knowledge/metrics/list|create|update|delete` | 指标 CRUD |
| `POST /api/knowledge/links/page` | 需求↔页面关联（body 带 action） |
| `POST /api/knowledge/links/metric` | 需求↔指标 |
| `POST /api/knowledge/links/data-source` | 指标↔数据源 + fieldMapping |
| `POST /api/knowledge/search` | `{query, filters, topK}` → chunks + citations |
| `POST /api/knowledge/page-summaries/rebuild` | 供 free-page 发布后调用 |
| `POST /api/knowledge/plans/list|detail|confirm|reject` | 规划状态流转 |
| `POST /api/knowledge/jobs/list|detail` | 任务查询 |

**free-ai（新增）**

| 接口 | 说明 |
| --- | --- |
| `POST /api/ai/page/plan` | 同步 JSON：意图 + 检索 → PagePlan，返回 `planId` |
| `POST /api/ai/page/generate` | SSE：`planId` + 确认后的 plan → PageSchema（复用配额/流锁） |
| `GET /api/ai/page/plan/detail?planId=` | 规划详情与引用 |

> 也可不新增 `/api/ai/page/*`，而是给 `/api/ai/chat/stream` 增加两个 scene。二选一，倾向独立接口：规划是同步短请求，不值得套 SSE。

**内部接口**（网关不路由，`X-Internal-Token` + `X-User-Id` + `X-Request-Id`）

- `POST /internal/knowledge/retrieve`、`POST /internal/knowledge/plans`、`GET /internal/knowledge/catalog`
- `POST /internal/knowledge/pages/index`（free-page 回调）

### 3.6 指标与公式服务的预留口子（本期不实现）

**决策**：本期只做「指标定义 + 绑定 + 静态字段校验」。指标值的实际获取仍由浏览器按 `pg_data_source` 调用三方接口；独立的指标 / 公式远程服务后期接入，**不阻塞 P0/P1**。

三层解耦：

| 层 | 本期 | 后期 |
| --- | --- | --- |
| 定义层 `rq_metric` | 口径、单位、`calc_formula` 文本 | 公式版本化、公式 DSL |
| 绑定层 `rq_metric_datasource` | `data_source` + `field_mapping` | 增加 `source_type=metric_api` / `provider_id` |
| 执行层 | 浏览器直连三方 | 后端指标代理、公式引擎、指标服务 |

**字段预留（现在建表就加上，默认值保证现有逻辑不变）**：

- `rq_metric.calc_mode`：`remote`（默认，三方算好返回）/ `local`（平台算，本期不执行）/ `metric_service`（走指标服务）
- `rq_metric.formula_ref`：公式正文或外部引用，本期只作文本展示与检索
- `rq_metric.formula_version`：口径版本，供后续漂移检测
- `rq_metric_datasource.source_type`：`data_source`（默认）/ `metric_api`
- `rq_metric_datasource.provider_id`：后期指标服务 / 供应商 id，可空

**执行层 SPI（后期加，不改调用方）**：

```java
public interface MetricValueProvider {
    String type();                          // data_source | metric_api | formula
    MetricValue resolve(MetricQuery query); // metricCode + env + timeRange + dimensions
}
```

- 本期只有 `DataSourceWebMetricProvider`：返回「去哪个数据源、取哪个字段」，**不代取**；
- 后期加 `MetricServiceProvider`（HTTP 调指标服务）与 `FormulaMetricProvider`（安全表达式引擎）；
- 公式引擎**禁止用 SpEL / Groovy 直接执行用户公式**，必须白名单函数 + 超时 + 无 I/O。

**推荐的接入方式：把指标服务注册成 data source**

- `pg_data_source.sourceType = metric-service`，URL 指向指标服务或后端代理；
- PageSchema 的 `apis` 仍绑 `dataSourceId`，**生成、校验、渲染零迁移**；
- 凭据留在服务端，公开页面只下发脱敏后的配置。

**校验演进**：

- 本期：静态校验 `field_mapping` 字段是否在 `pg_data_source.result` 中声明，缺失为 warning；
- 后期：指标服务提供 `/internal/metrics/describe`，校验升级为探测调用——属于增强，不破坏契约。

**明确不改**：PageSchema 的 `apis` / `dataSources` 结构、PagePlan 契约、free-ai 场景与 `ResultParser`。若后期确实需要页面直接绑定指标，只新增 `data.mode="metric"` 枚举值，不改 `dataSourceId` 的语义。

---

## 4. 知识入库与检索

### 4.1 Markdown 解析与切块

1. 解析器用 `commonmark-java` + GFM tables，不手写正则；保留标题、表格、代码块、列表。
2. 切块主单位：二/三级标题之间的 section；超长按段落窗口切，目标 300–600 中文字符，重叠 50–80 字符。
3. 表格整表保留；超长表格按行切，**每个子块重复表头**。
4. chunk 类型：标题命中「需求/背景/目标/范围/验收/指标/口径/规则」→ requirement / acceptance / metric_def；表格 → table；其余 narrative。
5. embedding 输入用 `文档标题 > heading_path\n\n正文`，存储文本保留原文，避免引用失真。
6. 幂等：`content_hash = sha256(rawText + parserVersion + chunkerVersion + params)`；版本未变不重切、不重嵌。

### 4.2 元数据与过滤

chunk 级过滤：`document_id`、`doc_version`、`module_id`、`page_ids`、`metric_codes`、`chunk_type`、`sensitivity`、`status`。

```json
{
  "query": "中长期分析",
  "filters": {
    "moduleId": "12", "pageId": "1001",
    "metricCodes": ["M001"], "sensitivity": ["internal"], "status": ["active"]
  },
  "topK": 12, "mode": "hybrid"
}
```

`sensitivity=confidential` 的文档默认不进 LLM 上下文，由检索层强制执行，不能依赖 prompt。

### 4.3 混合检索

- **P0（无向量）**：MySQL `MATCH(heading_path, text) AGAINST (... IN NATURAL LANGUAGE MODE)` + 结构化过滤 + 按 document/version 去重。
- **P1（混合）**：
  1. 关键词：MySQL ngram FULLTEXT 取 top 50；
  2. 向量：Qdrant `query_points` + payload filter 取 top 50；
  3. 融合：RRF `score = Σ 1/(60 + rank_i)`；同分优先 requirement/metric_def、同模块、较新版本；
  4. 去重：同 `document_id + heading_path` 只留最高分；同文档最多 2–3 个 chunk；
  5. 重排（P2）：`bge-reranker-v2-m3` 对 top 20 取 top 8。
- **引用**：每个 chunk 返回 `chunkId/documentId/title/version/headingPath/score/snippet`；Plan 与生成结果都带 `citations[]`，校验器检查 chunkId 必须存在于本次检索结果。

### 4.4 Embedding 前置探测

当前上游是标准对话接口网关，但只配置了 `/chat/completions`。已做无凭据探测：`POST /v1/embeddings` 与 `GET /v1/models` 都返回 **401（不是 404）**，说明网关可达且路由很可能存在，但**具体 embedding 模型与可用性仍需带 key 实测**。

```bash
curl -s -H "Authorization: Bearer $KEY" http://192.168.9.188:13000/v1/models
curl -s -X POST http://192.168.9.188:13000/v1/embeddings \
  -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -d '{"model":"bge-m3","input":["中长期分析"]}'
```

- 可用：优先 `BAAI/bge-m3`（1024 维，稠密+稀疏）或网关提供的 embedding 模型；
- 不可用：内网自托管 `text-embeddings-inference`（TEI）/ Xinference，暴露标准 `/v1/embeddings`；
- **不要用 chat 模型伪造向量**；不要把 LLM 的 WebClient 复用给 embedding 服务（会带出 LLM 密钥）；
- 敏感文档若走外部渠道，改用自托管 embedding/model。

### 4.5 页面逻辑索引

`rq_page_index` / `rq_page_logic` 不是页面正文复制，而是从 PageSchema 抽出的可检索摘要：

```json
{
  "pageId": "...", "pageName": "营收总览", "moduleId": "...",
  "summary": "按区域/时间展示营收趋势，含同比环比卡片与明细表",
  "elementTypes": ["line-chart", "card", "table"],
  "apiCodes": ["ds_revenue"], "dictTypes": ["region"], "variableCodes": ["apiBaseUrl"],
  "componentCount": 12
}
```

页面发布时重建；摘要本身也进向量索引，用户说「类似营收总览那种页面」时能召回。

### 4.6 向量库选型：PostgreSQL+pgvector vs Qdrant vs Milvus

| 维度 | PostgreSQL + pgvector | Qdrant | Milvus |
| --- | --- | --- | --- |
| 新增基础设施 | 一整套 PostgreSQL | **单容器** | etcd + MinIO + 多组件 |
| 与现有栈契合 | 需要新建 Postgres；团队无现成运维 | MySQL 仍是事实源，Qdrant 只做派生索引 | 独立集群 |
| 元数据过滤 | SQL WHERE，强 | payload 索引，强且低延迟 | 强 |
| 混合检索 | 需自组合 pgvector + 全文；中文分词要 zhparser/pg_jieba 自定义镜像 | 原生 prefetch + RRF，可接 dense+sparse | 原生 sparse+dense |
| 中文关键词 | 扩展要自己打包 | 配合 MySQL ngram 使用 | 同 Qdrant |
| 运维/备份 | 中等（需 DBA 知识） | **低**（volume + snapshot） | 高 |
| Windows/docker-compose | 容易 | **最容易** | 困难 |
| 本项目规模（万级 chunk） | 足够 | 足够 | 过剩 |
| 主要代价 | 第二种 SQL 方言；知识域要么搬去 PG，要么双写 | 向量索引最终一致，需要重试/对账 | 运维与资源 |

**结论：本项目选 Qdrant。**

理由：

1. 知识域的元数据继续放 MySQL，与仓库现有「MySQL 结构化 + Mongo 大 JSON」约定一致；Qdrant 只是**可重建的派生索引**，MySQL 是事实源，最终一致可接受。
2. MySQL 8 的 `ngram` FULLTEXT 已经覆盖中文关键词召回，不需要 PostgreSQL 的 FTS 作为理由引入第二套 SQL。
3. Qdrant 单容器、payload 过滤强、原生 dense+sparse RRF，运维成本最低，最符合当前团队规模。
4. 规模是千级文档 / 万级 chunk，远未到 Milvus 的适用区间。

**兜底：PostgreSQL + pgvector。** 仅当组织在 6–12 个月内统一 Postgres，或明确不允许再加一种存储时采用；此时把 chunk 元数据与向量一起放 PG，接受迁移与新方言成本。

**不推荐现在上 Milvus。** 备份恢复复杂、组件多，当前规模用不上。

> P0 如果连 Qdrant 都不想引入：只做 MySQL ngram 关键词检索即可，向量留到 P1；不要为此自研 ANN 索引。

---

## 5. Agent：先规划、再生成

### 5.1 流程

```
用户输入「做个中长期分析」
 ① [free-ai] 意图解析（规则优先/轻量 LLM）：分析类型、时间范围、维度、模块
 ② [free-ai] 调 free-knowledge 检索：需求 chunk + 页面逻辑 + 指标 + 数据源 + 组件能力
 ③ [free-ai] LLM #1 输出 PagePlan JSON（含 citations）
 ④ 确定性校验 Plan（组件类型/资源存在/指标有数据源）
 ⑤ [free-knowledge] 持久化 Plan，返回 planId
 ⑥ [前端] 展示 Plan：章节、组件、绑定、引用、风险/待确认项；用户修改/确认
 ⑦ [free-ai] 场景 page_generate_from_plan：读取确认版 Plan + 选中组件的完整 props schema + 资源详情
 ⑧ LLM #2 输出完整 PageSchema（SSE）
 ⑨ 确定性校验 → 失败则 JSON Patch 修复（≤2 轮）→ 预览
 ⑩ 用户保存仍走 free-page 现有 /api/pages/update
```

### 5.2 PagePlan 契约（建议冻结）

```json
{
  "planVersion": "1.0",
  "intent": {
    "summary": "按月中长期贷款余额与增速分析",
    "analysisType": "trend",
    "timeRange": {"type": "relative", "value": "last_24_months"},
    "dimensions": ["productType", "region"],
    "filters": [{"field": "loanTerm", "op": "in", "value": ["mid", "long"]}]
  },
  "page": {"pageId": "1001", "pageName": "中长期贷款分析", "moduleId": "12", "layout": "grid"},
  "sections": [
    {
      "key": "s1",
      "elementId": "el_plan_s1",
      "title": "余额趋势",
      "purpose": "展示近 24 个月中长期贷款余额变化",
      "componentType": "line-chart",
      "componentSource": "system",
      "layout": {"span": 12, "order": 1},
      "props": {"smooth": true, "showLegend": true},
      "data": {
        "mode": "dataSource", "dataSourceId": "9001", "dataSourceCode": "ds_loan_trend",
        "params": {"granularity": "month"},
        "fieldMapping": {"x": "month", "y": "balance"},
        "metricCodes": ["M001"]
      },
      "citations": [{"chunkId": "7001", "documentId": "501", "title": "中长期贷款需求", "heading": "3.2 指标口径"}],
      "confidence": 0.86,
      "assumptions": ["统计口径按月末余额"]
    }
  ],
  "resources": {"dataSourceIds": ["9001"], "dictTypes": ["dict_loan_type"], "variableCodes": ["yearRange"], "metricIds": ["M001"]},
  "risks": ["指标 M001 仅在 prod 环境配置数据源"],
  "openQuestions": ["是否需要按地区下钻？"]
}
```

关键设计：

- `elementId` 由 Plan 预分配，生成阶段必须复用 → 可按 id 做 Plan↔PageSchema 一致性校验，不需要给元素加前端不认识的字段。
- 所有资源在 Plan 阶段解析成 **id + code 双写**，用户确认前就能发现资源不存在。
- `citations` 必须来自检索结果，不允许模型自由生成。
- `confidence / assumptions / openQuestions` 给人看，也作为评测维度。

### 5.3 为什么 v1 不做 MCP ReAct

1. 上游能力未验证：`ChatMessage` 只有 role/content，`ChatChunkParser` 丢弃 `delta.tool_calls`，请求体没有 `tools`；要先改 5 个类并探测网关。
2. 现有 15 个场景全部 `response_format=json_object`，工具轮与最终 JSON 轮要分开处理。
3. 检索需求是封闭集合：需求、页面、指标、数据源、组件目录可由服务端一次性取好，不需要模型决定调用顺序。
4. 180s 预算与单用户单流下，2 轮工具调用会显著拉长时延；确定性 pipeline 可单测、可回放。
5. MCP 设计文档保留，P2 用于开放式探索（查任意数据源字段、跨模块找相似页面）。

### 5.4 时延预算（按 180s SSE 上限设计）

| 阶段 | 预算 | 说明 |
| --- | --- | --- |
| 意图解析 | 0–3s | 规则优先 |
| 检索（MySQL + Qdrant 并行） | <1.5s | |
| LLM Plan | 15–40s | `max_tokens=8192` |
| Plan 校验 | <500ms | |
| 用户确认 | 不计入 | 独立请求 |
| LLM 生成 | 60–120s | 先设 65536，按实测调整 |
| 校验 | <1s | |
| 修复 | 20–60s | 最多 1 轮；总耗时 >150s 时跳过 |

每次上游调用传「剩余预算」；超过阈值直接返回 `validation` 错误，不硬等超时。网关 `/api/ai/**` 240s response-timeout 不变。

---

## 6. 组件契约与校验/修复

### 6.1 组件契约（P1 前置）

> **进度（2026-11-04）：描述符入库 + 契约派生已完成。** 54 个 system 组件已通过 `POST /api/components/import` 写入 Mongo `component_schemas`（`attrs` / `config` / `events` / `slots`），1 个 composite 写入 `component_contents`；`GET /api/components/detail?id=` 可懒加载整份描述符。**`POST /api/knowledge/components/sync` 已能一次取回整页描述符（`includeSchema=1`）并派生 `contract` 写入 `rq_component_capability`；剩余：catalog 精简目录、`semanticDesc` / `useWhen` 的人工补全。**

**事实源：MySQL `pg_component`（注册元数据）+ MongoDB `component_schemas`（描述符）。** V6 起 `pg_component_config` 已并入 `pg_component`。前端不在每次生成请求里临时上传组件目录；`rq_component_capability` 只是从这两处同步出的**可检索只读副本**，生成校验读 free-page 的详情接口。

存储分工（按组件类别）：

| 组件类别 | `pg_component` | 描述符存储 | `schema_ref` / `content_ref` |
| --- | --- | --- | --- |
| system | 一行，`type='system'` | 整份前端 `*_Schema.ts`（`attrs` / `config` / `events` / `slots`）存 Mongo `component_schemas.schema` | `schema_ref` → `component_schemas._id` |
| business | 一行，`type='business'` | 同上，前端提供 schema 文件 | `schema_ref` |
| composite | 一行，`type='composite'` | 不含 schema，只存由 system/business 组件搭建出的结构 | `content_ref` → `component_contents._id` |

各列职责：

| 列 | 用途 |
| --- | --- |
| `code` | 组件注册键，唯一，是 PageSchema 元素类型的唯一来源（原 `pg_component_config.type`） |
| `type` | 组件类别 system / composite / business（原 `source` 扩展为三分类） |
| `name` / `group_name` / `sort` / `child_types` | 面板展示与可组合约束 |
| `status` | 0 停用 / 1 启用 / 2 下线 / 3 废弃（原 `disabled` 折算） |
| `schema_ref` | system / business 的整份描述符，指向 Mongo `component_schemas` |
| `content_ref` | composite 的子树结构，指向 Mongo `component_contents` |

关系约束：

- 所有组件（系统 / 组合 / 业务）都只有一行，不再有「资产表 + 注册表」双写；
- `pg_component.code` 是 PageSchema 的 `type`；
- `pg_component.code` 已有 `uk_code_active` 函数唯一索引（见 V6）；
- `type` 不可跨类转换（composite ↔ system/business 返回 1200），`code` 创建后不可改。

描述符文档（`component_schemas.schema` 原样保存前端默认导出；`attrs` 是**控件数组**，不是对象）：

```json
{
  "attrs": [
    { "type": "Title", "label": "字段映射", "key": "dataMap" },
    { "type": "Switch", "label": "缩放", "name": "showZoom" },
    { "type": "function", "key": "xField", "rendererName": "ResponseFieldSelect" }
  ],
  "config": { "props": {"showZoom": true}, "style": {} },
  "events": [{"value": "click", "name": "点击"}],
  "slots": [{"name": "default", "virtual": false, "props": {}}]
}
```

**派生后的机器可读契约**（2026-11-04 落地）：

- 落点：`rq_component_capability.contract`（1 列 JSON），由 `ComponentContractDeriver` 从描述符派生；
- 形态：`{props, events, slots, binding, styleDefaults, examples}`，四部分一起生成、一起替换，所以不拆列；
- `props` 以**点分路径**为键（`formWrap.size`，兼容描述符里 `name: ['formWrap','size']` 的嵌套路径），值为
  `{path, type, control, label, group, enum, default, binding, opaque}`；
- `binding` 只收录能从描述符识别的绑定（`ResponseFieldSelect` → `dataSource.fields`，
  `ConfigFieldEditor` → `dataSource.config`），识别不出的自定义编辑器标 `opaque`，校验时只告警；
- `Title` 条目只是面板分组标题，不产生属性；`config.props` 里有、`attrs` 没声明的键按默认值补类型；
- 来源与可信度：派生的记 `schema_source=derived`、`confidence=0.3`；`registry` / `manual` 的契约
  **不会被 sync 覆盖**（留给前端 registry 导出或人工修正）。

```json
{
  "props": {
    "showZoom": { "path": ["showZoom"], "control": "Switch", "type": "boolean", "default": true },
    "xField": { "path": ["xField"], "control": "ResponseFieldSelect", "type": "string", "binding": true }
  },
  "events": { "click": {"name": "点击"} },
  "slots": null,
  "binding": { "dataSource": {"fields": ["xField"], "fieldSource": "contract.responseData"} },
  "styleDefaults": null
}
```

和描述符的分工：**描述符面向编辑器**（画什么控件、中文 label、分组、默认值），**契约面向 AI 与校验器**
（字段能不能填、什么类型、取值集合、是否绑定数据源）。描述符不扩展字段，契约不反向写回 Mongo。

三条补齐路径（按优先级）：

1. **主路径：前端导出 + 批量导入（已实现，当前覆盖率 100%）**。system/business 组件由前端提供 schema 文件，经 `POST /api/components/import`（`items[]` 按 `code` upsert，整批同一事务）或单条 `POST /api/components/create` 写入 `component_schemas`；composite 的 `content` 写入 `component_contents`。**现状：54 个 system 组件描述符已入库、1 个 composite 结构已入库，当前注册表无缺失。**
2. **存量 PageSchema 反推（兜底）**：扫描 Mongo `page_schemas.elements/elementsMap`，按 type 聚合 prop key/值类型/频率，结合 `component_schemas.schema.config` 生成 draft 契约，低 confidence，人工审核转正。
3. **composite 启发式提取（P2）**：从 `component_contents.content` 提取默认 props/子树，只作建议。

同步与读取：

- 列表接口保持精简：`POST /api/components/list` 默认只返回注册元数据（不含 `schema` / `content`）；编辑器面板的 `defaultConfig` 由 `GET /api/pages/bootstrap` 的 `componentConfigs` 提供；知识域同步时传 `includeSchema=1` 取回整页描述符；
- 整份描述符按需懒加载：`GET /api/components/detail?id=`；
- 未来 catalog 接口可在此基础上加 `?moduleId=&withSchema=`，Plan 阶段只下发精简目录；
- free-knowledge 的 `rq_component_capability` 由 `POST /api/knowledge/components/sync` 拉取（`includeSchema=1`）并派生契约，用于 FULLTEXT 与后续向量召回；`GET /api/knowledge/components/detail?type=` 返回完整契约，`list` 不返回契约明细；
- 生成校验：组件**是否存在**读 free-page 的启用项（`status=1`）；**props 约束**读 knowledge 的契约副本（天然允许同步延迟，未知 props 先告警）。

覆盖率门槛：有派生契约的组件占实际使用组件的比例 <80% 时，生成结果标 `catalogCoverage=low`，校验器对未知 props 只告警。**当前注册表 54/54 个 system 组件已有完整 schema（100%），`contract` 可在 sync 后全量派生；实际覆盖率以 `POST /api/knowledge/components/sync` 返回的 `withContract` 为准。**

### 6.2 确定性校验规则（服务端必做）

| 类别 | 规则 |
| --- | --- |
| 结构 | 根对象；`elements` 数组、`elementsMap` 对象；双向一致（无孤儿）；id 唯一且 `^[A-Za-z0-9_-]{1,64}$`；parentId 一致、DFS 无环；schema 字节数 ≤ `ai.limits.max-schema-bytes` |
| 组件 | `type` ∈ 启用的 `pg_component`（`status=1`）且 `code` 存在于注册表；`childTypes` 约束；`props` 按 schema `attrs` 派生契约校验 type/required/enum；未知 props 先告警 |
| 绑定 | 元素引用的 `apis` key 存在；`dictType` 存在且启用；`variable code` 存在；`dataSourceId/code` 存在、未删除、属于当前 module；code 重复报 `E_AMBIGUOUS_RESOURCE` 并要求用 id |
| 指标 | `rq_metric_datasource` 映射存在；字段映射字段在数据源 result 中出现（能做则做，P2） |
| Plan 一致性 | 确认版 Plan 的每个 `section.elementId` 在 PageSchema 中存在且组件类型一致；不允许 Plan 外新 section（除非 `user_added`）；dataSourceId 与 Plan 一致 |
| 引用 | 所有 `chunkId` 属于本次检索结果；文档版本未归档 |

### 6.3 修复

- 只给模型「校验报告 + 当前 schema + 确认版 Plan + 允许的组件/资源清单」；
- 要求返回 **JSON Patch（RFC 6902）**，服务端用 `zjsonpatch` 应用后重新全量校验；避免整份 schema 重发导致截断；
- 最多 2 轮；仍失败返回 `validated=false` + 结构化 issues，前端允许人工修改或重试；
- 修复轮不得改变 Plan 的 section 结构；要改 Plan 就回到规划阶段让用户确认。

代码落点（free-ai）：

```
client/KnowledgeClient.java
validate/PageSchemaValidator.java
validate/ValidationIssue.java
validate/PageSchemaRepairService.java
scene/PagePlanScene.java
scene/PageGenerateFromPlanScene.java
scene/PageRepairScene.java
```

`ResultParser` 保持只解析；`ParsedResult` 增加 `validation`。

---

## 7. 分阶段路线图

### P0（后端 3–5 人周，前端 1–2 人周）：知识底座

**目标**：不做 Agent，先完成知识管理：导入需求、建立关联、按关键词找到依据。**组件契约已不再阻塞本期**（描述符已全部入库）；P0 唯一前置只剩三类资源 code 唯一索引。

交付物：

- 新建 `free-knowledge`：MySQL `free_knowledge` + Mongo `free_knowledge`，统一 `R`、Knife4j、雪花 id/软删。
- 表：`rq_document/version/chunk/metric/metric_datasource/doc_page_link/doc_metric_link/page_index/job`（`component_capability` 建表保留，暂不填充）。
- Markdown 导入 + 同步解析/切块 + `FULLTEXT ngram` 索引；`POST /api/knowledge/search` 关键词检索。
- 关联 API：需求↔页面、需求↔指标、指标↔数据源。
- 指标预留字段：`calc_mode` / `source_type` / `provider_id` / `formula_ref` / `formula_version` 建表即带上，默认 `remote` / `data_source`；本期只做静态字段校验，不实现执行（见 §3.6）。
- 页面索引：解析 PageSchema 的 `apis/dicts/variables/elements` → `rq_page_index`；发布后回调重建。
- **前置**：资源 code 清洗 + 唯一索引。
- 基础设施：网关 `/api/knowledge/** → lb://free-knowledge`（60s），compose `expose: 8084`，Nacos 配置。

验收：

- 上传一份真实 Markdown 需求，5 分钟内可检索到「中长期」相关章节；
- 能把需求链接到一个已发布页面和两个指标，并看到指标对应的数据源；
- 检索支持模块/文档类型过滤，空结果有明确提示；
- 重复 code 清单为 0。

> 组件契约：**描述符已全部入库**（54 个 system 组件 + 1 个 composite），`POST /api/components/import` 已实现；P0 不再被组件阻塞。P1 前置只剩 `catalog` 接口与读时派生的 props 契约（见 §6.1）。

### P1（后端 4–6 人周，前端 2–3 人周）：向量 + 先规划后生成 + 校验

交付物：

- Embedding 探测与接入；批量嵌入任务；`embedding_status` 流转。
- Qdrant 单容器（内网、API key、volume + snapshot），collection `rq_chunks_v1`，payload 索引。
- 混合检索 + RRF + 引用；`/internal/knowledge/retrieve`。
- free-ai 三个场景：`page_plan`、`page_generate_from_plan`、`page_repair`；`KnowledgeClient`。
- Plan 持久化 + 确认/驳回 API；候选 schema 存 `ai_page_drafts`。
- **组件契约（P1 前置，✅ 描述符 + 契约派生已完成）**：system/business 的整份描述符已写入 Mongo `component_schemas`（`pg_component.schema_ref`），composite 结构已写入 `component_contents`（`content_ref`），当前注册表 100% 覆盖；`import` 与 `create` 已可用。**`POST /api/knowledge/components/sync` 带 `includeSchema=1` 拉取描述符并派生 `contract` 到 `rq_component_capability`；剩余：`catalog` 接口、`semanticDesc` / `useWhen` 人工补全。存量 Schema 反推降级为兜底（当前无缺失）。** 详见 §6.1。
- `PageSchemaValidator`；SSE `validation` 事件。
- 评测集：30 条查询 + 20 个页面黄金样例；记录 recall@5、Plan 章节匹配率、校验通过率、修复轮数、时延、token。

验收：

- 「中长期分析」→ Plan 每个 section 有组件类型、数据绑定、引用来源，用户可改；
- 确认后生成 PageSchema，黄金集确定性校验通过率 ≥90%；
- 数据源/字典/变量绑定 100% 存在（按 id 校验）；
- 端到端 P95 <150s（不含用户确认）。

### P2（后端 5–8 人周，前端 2–4 人周）：质量与治理

- Reranker、增量重嵌、embedding 模型版本迁移。
- 漂移检测：`content_hash` / `schema_hash` / 资源 code 集合对比；页面标记「需求已过期」。
- DB-backed job + 线程池 + Redis 锁；多实例安全领取、重试、死信（不引 MQ）。
- 权限与审计：`rq_doc_acl`、`rq_audit_log`、密级与脱敏；confidential 文档默认不进 LLM。
- 评测与可观测：`docs/knowledge-eval/*.jsonl`、回归 runner、成本/时延看板。
- 可选：MCP tool calling 用于开放式探索；PDF/Word/Confluence 解析器 SPI。
- 指标 / 公式服务接入：实现 `MetricValueProvider`（`metric_api` / `formula`），可选 `FormulaMetricProvider`（白名单表达式引擎）；指标服务提供 `/internal/metrics/describe` 后，把字段校验升级为探测调用（见 §3.6）。
- 生成质量：组件示例库、同模块页面 few-shot、Plan 模板复用。

验收：漂移告警可见；ACL 生效；任务可重试可观测；评测基线可回归。

> 总量约 3–4 个月（1–2 人）。如果只能先做一件事：**P0 的知识底座 + 资源 code 唯一性**，它单独就有价值，且是后续一切的地基。

---

## 8. 风险与取舍

| 风险 | 说明 | 对策 |
| --- | --- | --- |
| 检索质量 | 中文长句、表格、同义词导致召回差 | ngram + 向量 + RRF；30–50 条评测集；P2 上 reranker；引用可人工核对 |
| 文档/页面漂移 | 需求更新后页面未改，生成仍引用旧需求 | 版本化 + hash；页面标记 stale；生成优先当前 active 版本并提示风险 |
| 资源 code 重复 | 同名 dataSource/dict/variable 导致绑定歧义 | P0 清洗 + 函数唯一索引；生成/校验一律用 id |
| 发布快照 vs 实时资源 | 页面快照冻结，模块资源实时 | 页面索引记录快照版本 + 资源 code 集合；生成按当前资源校验；漂移检测对比差异 |
| 180s / token 预算 | Plan + 生成 + 修复串行会超时 | Plan 独立请求；生成阶段只允许 1 轮修复；硬截止；必要时拆 section 生成 |
| 上下文上限 | 整篇需求会爆 `max-input-chars=60000` | 只传 chunk + 摘要；组件目录精简；Plan 替代整页重述；静态前缀放前面 |
| 数据出网 | 需求文档经内网网关到外部模型渠道 | 密级 + 检索层强制过滤 + 脱敏；确认渠道归属；敏感文档用自托管模型/embedding；审计发送的 doc/chunk id |
| 权限 | `@RequirePerm` 目前零使用；知识库会跨模块 | P1 先按 owner/module 做可见性；P2 加 ACL；内部接口加 `X-Internal-Token`；网关不路由 `/internal/**` |
| 成本 | 每次生成 2–3 次调用 + 大 token；日配额 200 次/2M token | 按场景记账；Plan 用短输出；缓存检索/组件目录；修复用 JSON Patch |
| 上游能力不确定 | 网关可能不支持 embeddings/tools | P0 先探测；不支持则自托管 embedding；tools 不作为 v1 依赖 |
| 组件契约覆盖率 | 大量组件没有派生契约（composite / 无描述符） | sync 后看 `withContract`；覆盖率 <80% 时降低校验强度并标记 |
| Qdrant 运维 | 默认无认证、与 MySQL 最终一致 | 仅内网 expose、开 API key、volume + snapshot；按 chunk id 幂等 upsert；失败重试，MySQL 是事实源 |

---

## 9. 验证方式（本轮为分析，下列为 PoC 验收）

1. **Embedding 探测**：带 key 调 `/v1/models` 与 `/v1/embeddings`；不可用则起 bge-m3，测 10 条中文 query 召回。
2. **检索 PoC**：导入 10–20 份 Markdown 需求，人工标注 30 条「query → 正确需求/指标」，验证 recall@5 与引用可回溯。
3. **关联 PoC**：选 1 个已发布页面，建立需求/指标/数据源关联，验证「从需求反查页面与数据源」。
4. **组件契约 PoC**：导出 5 个高频组件 props schema，让模型按契约生成含图表+卡片的页面，跑 §6.2 校验。
5. **规划 PoC**：同一句「中长期分析」生成 3 次 PagePlan，人工评估 sections/组件/绑定；确认后生成，统计校验通过率与耗时。
6. **服务边界 PoC**：free-ai 经 Nacos 只读调用 free-knowledge，超时/失败降级不阻塞 SSE。

---

## 10. 建议的下一步

1. **组件侧收尾（可与 P0 并行）**：补 `GET /api/components/catalog`；`semanticDesc` / `useWhen` 由人工或前端 registry 补充（props/events/slots/binding 已由 sync 派生）；P1 规划场景上线前把 `catalog` 接进 Plan。
2. **资源 code 唯一索引**：当前重复 code 为 0，可直接给 `pg_data_source` / `pg_variable` / `pg_dict` 加函数唯一索引，解除 P0 最后前置。
3. **开工 P0 知识底座**：新建 `free-knowledge`（8084）模块、`free_knowledge` MySQL/Mongo 库、Markdown 导入 + 切块 + FULLTEXT ngram 检索、文档/需求/指标/关联 API。
4. 同时做 §4.4 的 embedding 探测与 §5.3 的 tools 探测（半天到一天，决定 P1 选型；不影响 P0）。
5. 用 2–3 份真实需求 Markdown 手工走一遍 §4.1 切块与 §5.2 PagePlan，校准契约后再冻结表结构。
6. P0 交付后再评估是否把检索以 MCP 暴露给 free-ai，避免一开始就上工具调用。

---

## 明确不做（避免过度设计）

- 不做全自动 MCP Agent / 多 Agent 协作 / 自动发布页面。
- 不引 Milvus、Elasticsearch、Kafka/RabbitMQ、MinIO/S3、图数据库。
- 不自研向量索引、Markdown 解析器、JSON Schema 校验器。
- 不实现指标计算引擎 / 公式执行（本期只留 `calc_mode` / `source_type` / `MetricValueProvider` 口子，见 §3.6）。
- 不做 PDF/OCR/Confluence（先把 Markdown 跑通）。
- 不做多租户（可在新表预留 `tenant_id DEFAULT 0`，不实现逻辑）。
- 不做微调、实时协作编辑、组件 DSL 重写。
