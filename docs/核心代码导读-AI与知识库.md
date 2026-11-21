# 核心代码导读：AI 与知识库

> 目的：在进入 P2-3 之前，能快速把 free-ai / free-knowledge 的主链路、契约和边界过一遍。  
> 建议阅读顺序：先看调用链，再看关键类，最后跑反例。
>
> 2026-11 结构更新：free-ai 的 service 已统一为接口 + `service/impl`，读实现时以 `*Impl` 为准。
> 新拆分：`ReferenceApiNormalizer`、`ComponentPropsChecker`、`PagePlanResourceBuilder`、
> `ChatContextPreparer`、`SearchSnippetHighlighter`、`DocumentSourceFields`、
> `PageVersionQueryService`、`MetricResolveService`。

---

## 0. 三条主链路

### 生成

```text
/api/ai/chat/stream
  → 场景选择（page_generate / page_modify / page_generate_from_plan）
  → 参考页 / 组件目录 / 平台资源 / 知识引用
  → 模型输出
  → ResultParser
  → SchemaTreeNormalizer
  → BindingNormalizer
  → PageStyleNormalizer / ComponentStyleNormalizer
  → PageSchemaValidator
  → PageRepairService（有错时）
  → done.result
```

### 知识

```text
文档上传/导入
  → Parser
  → Markdown
  → MarkdownChunker
  → rq_document / rq_document_version / rq_chunk / Mongo 原文
  → Embedding / Qdrant（可选）
  → 检索
```

### 权限 / 评测

```text
JWT → @RequirePerm → 页面/文档 ACL
生成 → golden set → apply smoke → gate → drift → 告警
```

---

# 第一部分：free-ai

## 1. 入口

| 接口 | 文件 |
| --- | --- |
| SSE 对话 / 生成 | [AiChatController.java](free-ai/src/main/java/com/free/ai/controller/AiChatController.java) |
| Plan → confirm → generate | [AiPageController.java](free-ai/src/main/java/com/free/ai/controller/AiPageController.java) |
| 漂移看板 | [AiEvalDriftController.java](free-ai/src/main/java/com/free/ai/controller/AiEvalDriftController.java) |
| 告警 | [AiEvalAlertController.java](free-ai/src/main/java/com/free/ai/controller/AiEvalAlertController.java) |
| 基线审批 | [AiEvalBaselineController.java](free-ai/src/main/java/com/free/ai/controller/AiEvalBaselineController.java) |

核心编排：

[AiChatServiceImpl.java](free-ai/src/main/java/com/free/ai/service/impl/AiChatServiceImpl.java)

关键方法：

```java
public SseEmitter stream(ChatStreamDTO dto, Long userId)
private ValidationOutcome validateAndRepair(...)
```

---

## 2. 生成主流程

文件：

[AiChatServiceImpl.java#L478-L535](free-ai/src/main/java/com/free/ai/service/impl/AiChatServiceImpl.java#L478-L535)

```java
List<String> treeWarnings = schemaTreeNormalizer.normalize(
        parsed.getSchema(), state.componentCatalog);

List<String> bindingWarnings = bindingNormalizer.apply(
        parsed.getSchema(), state.referencePages);

pageStyleNormalizer.apply(parsed.getSchema());

List<String> componentStyleWarnings =
        componentStyleNormalizer.apply(parsed.getSchema());

ValidationResult result = safeValidate(parsed);

if (!truncated && !result.getErrors().isEmpty() && budgetLeft) {
    PageRepairService.RepairOutcome outcome =
            pageRepairService.repair(parsed.getSchema(), result,
                    state.platformResources, state.referencePages);
    ...
}
```

理解重点：

- 归一化顺序不能乱：**先树/childTypes，再数据绑定，再样式**；
- `BindingNormalizer` 依赖 `referencePages`；
- `ComponentStyleNormalizer` 依赖组件契约；
- 校验失败才进入 repair，且受预算限制。

---

## 3. 关键归一化器

| 类 | 作用 | 关键方法 |
| --- | --- | --- |
| [SchemaTreeNormalizer.java](free-ai/src/main/java/com/free/ai/semantic/SchemaTreeNormalizer.java) | 重建 `elements` 树、childTypes、补 Tab、清理脏字段 | `normalize(JsonNode, JsonNode)` |
| [BindingNormalizer.java](free-ai/src/main/java/com/free/ai/semantic/BindingNormalizer.java) | 补 DataCard/Chart/Table 数据映射、series、API 引用 | `apply(JsonNode, JsonNode)` |
| [PageStyleNormalizer.java](free-ai/src/main/java/com/free/ai/semantic/PageStyleNormalizer.java) | 页面/容器默认样式 | `apply(JsonNode)` |
| [ComponentStyleNormalizer.java](free-ai/src/main/java/com/free/ai/semantic/ComponentStyleNormalizer.java) | 按组件契约补 `styleDefaults` | `apply(JsonNode)` |
| [ComponentCatalogEnricher.java](free-ai/src/main/java/com/free/ai/semantic/ComponentCatalogEnricher.java) | 组件目录补齐/去重 | - |
| [SemanticContextEnricher.java](free-ai/src/main/java/com/free/ai/semantic/SemanticContextEnricher.java) | 字典/数据源/指标语义注入 | - |

### SchemaTreeNormalizer 的核心约束

```java
// 子节点键必须是 elements
node.remove("children");
node.putArray("elements");

// Tabs 下直接挂 TabPanelPage 时补 Tab
String tabId = findChildTab(nodes, parentId);
if (tabId == null) tabId = createTab(nodes, parentId, node);
node.put("parentId", tabId);

// 新节点必须写回 elementsMap
if (!elementsMap.has(id)) ((ObjectNode) elementsMap).set(id, node);
```

思考点：

- 为什么 `elementsMap` 为准重建树？
- 为什么非法 childType 只能提升到合法祖先，不能随便删？
- 为什么补出来的 Tab 必须同时写回 map？

### BindingNormalizer 的核心

- 按元素 id / title 找参考页；
- 补 `DataCard.dataList`、`ChartPro.grids/series`、`TablePro.columns`；
- 归一 `column → bar`；
- 表格列压到 8 列；
- 参考图有柱+线、生成图只有单系列时补缺失系列；
- 平台数据源从内联 URL 归一成 `sourceType=api` + `source.mode=reference`。

思考点：

- 哪些补齐是“确定性的”，哪些其实是猜测？
- 参考页缺失时，哪些字段会退化？
- 补 series 是否会引入用户没要求的线？

---

## 4. 校验与修复

### 校验

[PageSchemaValidator.java](free-ai/src/main/java/com/free/ai/validation/PageSchemaValidator.java)

主要错误/警告：

```text
SCHEMA_SHAPE
ELEMENT_ID
UNKNOWN_COMPONENT
CHILD_TYPE
MISSING_RESOURCE
UNKNOWN_PROP
PROP_TYPE
CONTRACT_MISSING
```

`checkProps`：

```java
ComponentContract contract = contractProvider.get(type);
Map<String, JsonNode> flattened = new LinkedHashMap<>();
flattenProps(propsNode, "", flattened);

for (var prop : flattened.entrySet()) {
    JsonNode expected = findDeclared(contract.propsSchema(), prop.getKey());
    if (expected == null) {
        add(warnings, seen, issue("UNKNOWN_PROP", ...));
    } else {
        checkPropType(expected, prop.getValue(), ...);
    }
}
```

思考点：

- 为什么 `UNKNOWN_PROP` 是 warning，不是 error？
- 契约不可达时为什么不能把结果判死？
- `catalogCoverage` 如何计算？

### 修复

[PageRepairService.java](free-ai/src/main/java/com/free/ai/service/PageRepairService.java)

```java
ChatRequest request = ...;
ChatCompletion completion = chatProvider.complete(request);
ParsedResult parsed = resultParser.parse(completion.getContent(), maxSchemaBytes);
```

### 解析失败修复

[PageParseRepairService.java](free-ai/src/main/java/com/free/ai/service/PageParseRepairService.java)

```java
RepairOutcome repaired = tryRepair(rawContent, parseWarnings);
if (repaired != null) return repaired;
return regenerate(originalMessages);
```

思考点：

- 为什么先“只修 JSON”，再“重新生成”？
- 为什么失败后必须保留原文？
- `parseRepairRounds` 和 `repairRounds` 的区别。

---

## 5. 解析与输出

[ResultParser.java](free-ai/src/main/java/com/free/ai/service/ResultParser.java)

负责：

- BOM；
- Markdown 代码围栏；
- 双层 JSON 字符串；
- 缺失闭合括号的 salvage；
- PageSchema / 信封 / raw。

[StructuredWarnings.java](free-ai/src/main/java/com/free/ai/service/StructuredWarnings.java)

把中文 warning 映射为：

```json
{
  "code": "DICT_REF_REMOVED",
  "severity": "warning",
  "target": "dicts",
  "action": "review",
  "message": "..."
}
```

思考点：

- 哪些 warning 需要 code，哪些只是提示？
- 前端按 code 跳转需要 target 怎么设计？

---

## 6. Prompt 与场景

目录：

```text
free-ai/src/main/resources/prompts/
├── page-generate/system.md
├── page-modify/system.md
├── page-plan/system.md
├── page-repair/system.md
├── page-generate-from-plan/system.md
├── common/page-schema-guide.md
├── common/output-envelope.md
└── scenes/
```

关键约定：

- 页面场景必须输出完整 JSON；
- `elements` 是真实子节点键；
- 用户说“只用/只放”时不要加额外组件；
- 趋势图两个指标要同时有 `bar` + `line`；
- `referencePages` 只复用接口/字段，不复制 token。

思考点：

- prompt 里哪些句子是“契约”，哪些是“模型偏好”？
- 加一句约束，是否会影响其他用例？

---

## 7. 外部客户端

| 客户端 | 作用 |
| --- | --- |
| [ReferencePageClient.java](free-ai/src/main/java/com/free/ai/client/knowledge/ReferencePageClient.java) | 同模块参考页，5 分钟缓存 |
| [KnowledgeClient.java](free-ai/src/main/java/com/free/ai/client/knowledge/KnowledgeClient.java) | 内部检索引用 |
| [KnowledgeComponentCatalogProvider.java](free-ai/src/main/java/com/free/ai/client/knowledge/KnowledgeComponentCatalogProvider.java) | 组件目录 |
| [ComponentContractProvider.java](free-ai/src/main/java/com/free/ai/client/knowledge/ComponentContractProvider.java) | 组件契约 |
| [MetricsClient.java](free-ai/src/main/java/com/free/ai/client/knowledge/MetricsClient.java) | 指标 |
| [PageResourceClient.java](free-ai/src/main/java/com/free/ai/client/page/PageResourceClient.java) | free-page 资源清单 |
| [SemanticPageClient.java](free-ai/src/main/java/com/free/ai/client/page/SemanticPageClient.java) | 语义上下文 |

思考点：

- 哪些调用失败可以降级，哪些必须报错？
- 缓存 TTL / 负缓存是否合理？
- 跨服务调用是否复用了错误的 RestTemplate？

---

## 8. 评测

| 文件 | 作用 |
| --- | --- |
| [EvalDriftService.java](free-ai/src/main/java/com/free/ai/service/EvalDriftService.java) | 读评测结果（库优先、磁盘兜底），latest/runs/trend/detail |
| [EvalAlertService.java](free-ai/src/main/java/com/free/ai/service/EvalAlertService.java) | 钉钉/飞书/通用 Webhook |
| [EvalBaselineService.java](free-ai/src/main/java/com/free/ai/service/EvalBaselineService.java) | 结构基线存取（`ai_eval_baselines`） |
| [EvalCaseService.java](free-ai/src/main/java/com/free/ai/service/EvalCaseService.java) | 用例集存取与版本（`ai_eval_case_sets`） |
| [run-p2-generation-eval.mjs](scripts/eval/run-p2-generation-eval.mjs) | 主执行器：取库里的用例 → 生成 → 与库里的基线比对漂移 → publish |
| [drift-lib.mjs](scripts/eval/drift-lib.mjs) | 漂移打分（唯一实现，执行器与基线比对共用） |
| [ab-variant.mjs](scripts/eval/ab-variant.mjs) | 变体 A/B（两臂各跑一轮，喂给自动裁决） |
| [p2-generation-golden-set.json](scripts/eval/p2-generation-golden-set.json) | 用例离线兜底（库为空 / 无 token 时用） |

> 评测结果与基线都落库（`ai_eval_runs` / `ai_eval_baselines`），前端看板有数据即说明入库正常。
> 原先的 `live-gate.mjs` / `drift.mjs` / `ci-gate.mjs` / `run-p2-apply-smoke.mjs` 及 `live/` 产物目录已清理。

---

# 第二部分：free-knowledge

## 9. 入口

| 接口 | 文件 |
| --- | --- |
| 文档 | [DocumentController.java](free-knowledge/src/main/java/com/free/knowledge/controller/DocumentController.java) |
| 文档 ACL | [DocumentAclController.java](free-knowledge/src/main/java/com/free/knowledge/controller/DocumentAclController.java) |
| 检索 | [KnowledgeSearchController.java](free-knowledge/src/main/java/com/free/knowledge/controller/KnowledgeSearchController.java) |
| 页面索引 | [PageIndexController.java](free-knowledge/src/main/java/com/free/knowledge/controller/PageIndexController.java) |
| 组件能力 | [ComponentCapabilityController.java](free-knowledge/src/main/java/com/free/knowledge/controller/ComponentCapabilityController.java) |
| 指标 | [MetricController.java](free-knowledge/src/main/java/com/free/knowledge/controller/MetricController.java) |
| 内部检索 | [InternalKnowledgeController.java](free-knowledge/src/main/java/com/free/knowledge/controller/InternalKnowledgeController.java) |

---

## 10. 文档入库主流程

[DocumentServiceImpl.java#L135-L270](free-knowledge/src/main/java/com/free/knowledge/service/impl/DocumentServiceImpl.java#L135-L270)

```java
MarkdownParser.ParseResult parsed = markdownParser.parse(markdown);
List<MarkdownChunker.ChunkDraft> drafts =
        markdownChunker.chunk(title, parsed.blocks());

String contentHash = ContentHash.of(markdown, parserVersion, properties.getChunk());

RqDocument document = new RqDocument();
document.setSensitivity(sensitivity);
document.setOwnerId(userId);
...
```

关键点：

- 原文进 Mongo `rq_doc_contents`；
- 元数据进 `rq_document`；
- 版本进 `rq_document_version`；
- 切块进 `rq_chunk`；
- `contentHash` 决定是否 `unchanged`；
- `sensitivity` 默认 `internal`。

思考点：

- 相同内容重复导入为什么不建版本？
- 解析器版本变化为什么要 bump `parserVersion`？
- 文档 ACL / 密级在哪一层过滤？

---

## 11. 解析器

目录：

```text
free-knowledge/src/main/java/com/free/knowledge/parser/
├── DocumentParser.java
├── DocumentParserRegistry.java
├── DocumentTypeDetector.java
├── DocumentFormat.java
├── impl/MarkdownDocumentParser.java
├── impl/PlainTextDocumentParser.java
├── impl/PdfDocumentParser.java
├── impl/DocxDocumentParser.java
├── impl/ConfluenceDocumentParser.java
└── confluence/ConfluenceStorageConverter.java
```

关键约束：

- 所有来源先转 Markdown，再走统一 `importMarkdown`；
- `parserVersion` 参与 `ContentHash`；
- `.doc` 不支持，提示另存为 `.docx`；
- 上传只保存转换后的 Markdown，不落原始文件。

---

## 12. 检索

[SearchServiceImpl.java](free-knowledge/src/main/java/com/free/knowledge/service/impl/SearchServiceImpl.java)

入口：

```java
public SearchResultVO search(KnowledgeSearchDTO dto)
```

模式：

```text
keyword：MySQL ngram FULLTEXT
hybrid：keyword top50 + embedding → Qdrant → RRF → MySQL 复核
```

关键方法：

```java
private SearchResultVO keywordSearch(...)
private SearchResultVO hybridSearch(...)
private boolean matches(RqChunk chunk, RqDocument document, Filters filters, ...)
```

`matches` 的复核：

```java
if (!Objects.equals(chunk.getVersion(), document.getCurrentVersion())) return false;
if (!filters.statuses().contains(document.getStatus())) return false;
if (!filters.sensitivities().contains(document.getSensitivity())) return false;
if (!documentAclService.canRead(document)) return false;
```

思考点：

- 为什么 Qdrant payload 不能作为最终权限依据？
- 为什么 hybrid 要回 MySQL 复核？
- 文档 ACL 在 keyword / hybrid 的哪一步生效？
- `total` 为什么可能不是全量？

---

## 13. 页面索引与参考页

### 页面索引

[PageIndexServiceImpl.java](free-knowledge/src/main/java/com/free/knowledge/service/impl/PageIndexServiceImpl.java)

[PageSchemaExtractor.java](free-knowledge/src/main/java/com/free/knowledge/service/support/PageSchemaExtractor.java)

从 PageSchema 派生：

- 元素类型；
- 接口；
- 字典；
- 变量；
- 数据源 code；
- 元素绑定。

存：

```text
rq_page_index（MySQL）
rq_page_logic（Mongo）
```

### 参考页

[PageReferenceServiceImpl.java](free-knowledge/src/main/java/com/free/knowledge/service/impl/PageReferenceServiceImpl.java)

给 free-ai 返回：

- APIs；
- 变量字段；
- 元素绑定；
- 不返回 headers/token/mockData。

思考点：

- 参考页为什么要脱敏？
- `schemaHash` 包含哪些版本信息？
- 页面发布回调失败为什么不阻塞发布？

---

## 14. 组件能力与契约

[ComponentCapabilityServiceImpl.java](free-knowledge/src/main/java/com/free/knowledge/service/impl/ComponentCapabilityServiceImpl.java)

[ComponentContractDeriver.java](free-knowledge/src/main/java/com/free/knowledge/service/support/ComponentContractDeriver.java)

流程：

```text
free-page components/list?includeSchema=1
  → rq_component_capability
  → ComponentContractDeriver
  → props/events/slots/binding/styleDefaults
```

关键点：

- `props` 以点分路径为键；
- `styleDefaults` 供 `ComponentStyleNormalizer` 使用；
- `schema_source=manual` 不被 sync 覆盖；
- `Tab` 不是注册组件，按结构节点处理。

---

## 15. 文档 ACL / 密级

[DocumentAclService.java](free-knowledge/src/main/java/com/free/knowledge/service/DocumentAclService.java)

核心：

```java
public boolean canRead(RqDocument document)
public boolean canEdit(RqDocument document)
```

规则：

- 无 ACL：
  - `public/internal` 可读；
  - `confidential` 仅 owner/admin；
- 有 ACL：
  - owner/admin；
  - user/role 授权；
  - `edit` 隐含 `view`。

生效位置：

- `DocumentServiceImpl.list/detail/listChunks/listVersions/update/delete`
- `SearchServiceImpl.keywordSearch`
- `SearchServiceImpl.matches`（hybrid）

---

## 16. 指标与关联

| 类 | 作用 |
| --- | --- |
| [MetricServiceImpl.java](free-knowledge/src/main/java/com/free/knowledge/service/impl/MetricServiceImpl.java) | 指标 CRUD、数据源绑定 |
| [MetricSuggestionServiceImpl.java](free-knowledge/src/main/java/com/free/knowledge/service/impl/MetricSuggestionServiceImpl.java) | 指标候选/建议 |
| [MetricCandidateExtractor.java](free-knowledge/src/main/java/com/free/knowledge/service/support/MetricCandidateExtractor.java) | 从文档抽指标 |
| [MetricLinkSuggester.java](free-knowledge/src/main/java/com/free/knowledge/service/support/MetricLinkSuggester.java) | 指标关联建议 |
| [DocLinkServiceImpl.java](free-knowledge/src/main/java/com/free/knowledge/service/impl/DocLinkServiceImpl.java) | 文档/页面/指标关联 |

思考点：

- 指标 code 与数据源字段如何映射？
- `fieldMappings` 的 `sourcePath` 相对谁？
- 建议/确认/落库的边界在哪里？

---

# 第三部分：跨模块契约

## 17. PageSchema

```text
PageSchema
├── pageId / pageName / moduleId
├── config
├── elements       // 树，子节点键也是 elements
├── elementsMap    // id -> element
├── apis
├── variables
├── dicts          // 数组
├── events         // 数组
└── version
```

硬性要求：

- 树和 map 同步；
- 子节点键是 `elements`；
- `dicts/variables/events` 是数组；
- 平台数据源是 `sourceType=api` + `source.mode=reference`；
- `childTypes` 决定父子关系。

---

## 18. 权限

```text
网关 JWT
  → @RequirePerm（功能权限）
  → 页面 ACL / 文档 ACL（数据权限）
  → 审计
```

按钮权限：

```text
sys_menu.type=button
  → role_menu
  → getUserPermissions
  → MeVO.actionPermissions
```

页面 / 文档 ACL：

```text
pg_page_acl
rq_document_acl
```

---

## 19. 配置

| 配置 | 作用 |
| --- | --- |
| `INTERNAL_TOKEN` | system/page/knowledge 内部调用 |
| `KNOWLEDGE_INTERNAL_TOKEN` | knowledge 自己的 /internal/** |
| `AI_EVAL_LIVE_ROOT` | live 基线目录 |
| `AI_EVAL_ALERT_*` | 钉钉/飞书/Webhook |
| `AI_API_KEY` | 模型密钥，不落库 |
| `QDRANT_*` | 向量索引 |

---

# 第四部分：建议的阅读顺序

1. `AiChatService` 的 stream / validateAndRepair；
2. `SchemaTreeNormalizer`、`BindingNormalizer`；
3. `PageSchemaValidator`；
4. `DocumentServiceImpl.importMarkdown`；
5. `SearchServiceImpl.search / keyword / hybrid / matches`；
6. `PageSchemaExtractor`、`PageReferenceServiceImpl`；
7. `DocumentAclService`；
8. 评测 runner / gate / drift。

---

# 第五部分：思考题

1. 为什么 `elements` 树必须从 `elementsMap` 重建？
2. 为什么 `UNKNOWN_PROP` 是 warning，而 `CHILD_TYPE` 是 error？
3. 为什么参考页需要 sanitize，而组件契约不需要？
4. 为什么文档 ACL 要在 hybrid 回表时再查一次？
5. 为什么 `COMPONENT_STYLE_DEFAULTS` 只补缺失，不覆盖？
6. 为什么 `@RequirePerm` 和页面 ACL 不能互相替代？
7. 为什么 live gate 默认 drift 只报告，不直接失败？
8. 哪些地方是“确定性补齐”，哪些是“模型猜测”？
