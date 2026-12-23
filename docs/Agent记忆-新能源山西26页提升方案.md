# Agent 记忆：新能源山西 26 个已迁移页面提升方案（给后端）

> **读者**：free-ai / free-knowledge / free-eval 后端
> **日期**：2026-12-23
> **输入资产**：模块「新能源-山西」（`moduleId=2134829534765789186` / slug `new-energy-shanxi` / code `newEnergyShanxi`）下 26 个已发布页面（test 环境，2026-12-23 导出）
> **配套种子数据**：[`agent-memory-seed-shanxi.json`](./agent-memory-seed-shanxi.json)（26 页清单 + 新增 3 条规则 + 修订 1 条 + 10 道题 + 2 道可选 + 首屏/事件验收清单）
> **前置文档**：[`Agent记忆-用已迁移页面提升方案.md`](./Agent记忆-用已迁移页面提升方案.md)（陕西 20 页方案，2026-12-18）、[`前端对接-生成质量-完整版.md`](./前端对接-生成质量-完整版.md)

---

## 0. 一页结论

26 个页面是**人工逐页对照原系统复刻并验证过的真实业务页面**，可以直接作为山西模块的参考页 / 范例 / 评测题来源，不需要重新微调模型。

和陕西相比，有三件事必须先说清楚：

1. **陕西的 23 条种子规则已经全局生效，不要重复导入。** 2026-12-23 查 `GET /api/ai/quality/items/stats`：`active=25`（manual 23 + auto 2）、`pending=7`、`retired=5`；23 条 manual 中包含陕西种子 22 条（R21 仍 pending，R20 文案已更新）。本文件只需要**新增 3 条 + 修改 1 条**（见 §3）。
2. **山西新增页要覆盖**：费用管理、原始数据、原始功率预测、中长期数据、中长期合约管理-分析、中长期持仓总览、现货交易决策-报量报价、驾驶舱；其中费用管理 / 原始功率预测用于新增评测题，原始数据 / 中长期数据可做可选/范例。
3. **`SearchForm` 查询/重置事件与首屏默认渲染是目前反复出问题的根因，不能只靠记忆规则。** 记忆规则单次最多注入 5 条且会轮转，实测用 3 条题面调 `items/preview` 时这 5 条里没有 SearchForm 事件/默认渲染规则；同时后端 `page-schema-guide.md` 缺少这条硬约束、`SchemaTreeNormalizer` 删除 SearchForm 内 Button 时会连同事件一起丢掉。必须同时改 **prompt 指南（常驻）+ normalizer + 生成后校验**；专章见 §5，可粘贴的 prompt 补充见附录 A。

---

## 1. 资产：26 个已迁移页面

### 1.1 数据概览（2026-12-23 导出，test 环境）

| 指标                      |                                                                                                                                                                                                                                                                                                                                数值 |
| ------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------: |
| 页面                      |                                                                                                                                                                                                                                                                                       26（全部 `published`，版本 `1.0.3`–`1.0.12`） |
| 元素节点（`elementsMap`） |                                                                                                                                                                                                                                                                                                                                1105 |
| 页面级接口                |                                                                                                                                                                                                                                                                                              247（全部 `/api/newEnergyShanxi/...`） |
| 页面变量                  |                                                                                                                                                                                                                                                                                      182（164 个有默认值，50 个含 `date.*` 表达式） |
| 元素类型                  | Flex 117、Text 107、CardPro 103、Select 76、Div 75、Button 74、ChartPro 67、TablePro 63、Condition 55、SearchForm 45、Tab 41、StatValue 29、DatePickerRange 28、DataCard 27、PageContainer 26、SideList 22、DatePicker 22、Pagination 20、RadioButton 19、Tabs 16、Grid 11、CheckBox 10、Image 10、RichText 8、Cascader 6、Input 4… |
| SearchForm                |                                                                                                                                                                                                                          45 个；**45/45 都有 `config.events.onSearch` + `onReset`**；查询字段 120/120 都以 `formItem.name` 绑定变量 |
| 事件 / 动作               |                                                                                                                                                                                                            312 个事件；`callApi` 439、`setVariable` 317、`resetVariable` 63、`download` 28、`refresh` 23、`navigate` 3、`message` 1 |
| 默认渲染相关              |          26/26 页至少 1 个 `autoLoad` 接口（合计 122/247）；94 个接口有 `autoLoadOrder`；173 个有 `requestArgs.args`、23 个有 `spreadArgs`、49 个有 `variableWrites`；180 个元素带 `config.api.apiId`（ChartPro 64、TablePro 53、SideList 22、Select 20…）；16/16 Tabs 有 `defaultActiveKey`；19/22 SideList `autoSelectFirst:true` |
| 弹框层                    |                                                                                                                                                                                                                                                                                                                    33 个 `overlays` |

> 口径说明：上一份《组合组件-新能源山西26页归纳评估》按较早时间的 26 页统计为 1100 个元素；本轮重新导出为 1105 个（页面版本已更新，如「复盘分析」204 元素、v1.0.8）。以本节导出为准。

**模块差异**：山西模块 `extensions: []`，当前没有启用 `date-switch` 能力，26 页也没有任何 `date.segment()` 用法；默认日期全部是 `date.today('date')` / `date.offset(-1,'date')` / `date.startOfMonth(...)` / `date.addDays(...)` 表达式。训练/评测时不要假设山西模块有按日期切换变体。

### 1.2 页面清单

| 页面                  | path                                                | pageId                | 版本   | 元素 | 接口 | 变量 | SF(有事件) | 结构                                  | 建议用途                                             |
| --------------------- | --------------------------------------------------- | --------------------- | ------ | ---: | ---: | ---: | ---------- | ------------------------------------- | ---------------------------------------------------- |
| 复盘分析              | `trade-check/revenue-overview`                      | `2134912532576088065` | 1.0.8  |  204 |   34 |   18 | 7 (7)      | 6 Tab / 6 图 / 12 表 / 1 侧栏         | 范例（204 元素超大页，超出单次生成预算，不做题）     |
| 中长期交易决策        | `long-term-trade/trade-decision`                    | `2134858022151401474` | 1.0.7  |   82 |   18 |   11 | 4 (4)      | 3 Tab / 6 图 / 3 表 / 3 侧栏 / 2 弹框 | 评测 JE7                                             |
| 私有数据导入          | `private-data-management/private-data-import`       | `2134908880075501570` | 1.0.8  |   71 |   26 |   19 | 4 (4)      | 4 Tab / 5 表 / 4 侧栏 / 6 弹框        | 可选评测 JE12                                        |
| 中长期持仓总览        | `long-term-trade/Positon-overview`                  | `2134881506843832322` | 1.0.11 |   71 |   22 |    7 | 3 (3)      | 3 Tab / 7 图 / 3 表 / 1 侧栏 / 2 弹框 | 范例（多页签大页，可选评测）                         |
| 结算报表              | `trade-check/final-report`                          | `2134904788775219202` | 1.0.6  |   62 |   17 |   11 | 2 (2)      | 6 Tab / 4 图 / 5 表 / 2 弹框          | 评测 JE4                                             |
| 复盘报告-预览         | `trade-check/preview`                               | `2134853321771069442` | 1.0.4  |   59 |    2 |    3 | 0 (0)      | 12 图 / 5 表                          | 范例（需 URL 参数，不做题）                          |
| 现货交易决策          | `spot-trade/spot-trade-decision`                    | `2134890017673850881` | 1.0.7  |   55 |   11 |   17 | 1 (1)      | 2 图 / 1 表 / 1 侧栏 / 5 弹框         | 评测 JE8                                             |
| 出清结果分析          | `long-term-trade/clear-analysis`                    | `2134852309756817410` | 1.0.8  |   47 |    9 |    3 | 3 (3)      | 3 Tab / 4 图 / 3 表 / 1 侧栏          | 范例（动态表头）                                     |
| 交易日历              | `transaction-calendar`                              | `2134847391671136258` | 1.0.3  |   47 |    4 |    7 | 0 (0)      | 1 图 / 2 表                           | 范例                                                 |
| 首页                  | `home`                                              | `2134910506861473794` | 1.0.6  |   45 |    9 |    3 | 0 (0)      | 4 图                                  | 范例（大屏，素材依赖多，不做题）                     |
| 驾驶舱                | `cockpit`                                           | `2134914601018077185` | 1.0.12 |   43 |    9 |    3 | 0 (0)      | 4 图                                  | 范例（大屏，不做题）                                 |
| 私有数据核对          | `private-data-management/private-data-verification` | `2134900697391050753` | 1.0.6  |   38 |    8 |   11 | 3 (3)      | 3 Tab / 6 表 / 2 弹框                 | 评测 JE3                                             |
| 出力分析              | `spot-trade/output-analysis`                        | `2134899946988122113` | 1.0.7  |   35 |    7 |    7 | 2 (2)      | 2 Tab / 4 图 / 1 表 / 1 侧栏 / 1 弹框 | 评测 JE5                                             |
| 电价分析              | `spot-trade/electrovalence-analysis`                | `2134838175715700738` | 1.0.7  |   31 |    5 |    3 | 3 (3)      | 3 Tab / 3 图 / 1 表 / 2 侧栏          | 评测 JE6                                             |
| 现货交易决策-报量报价 | `spot-trade/spot-trade-decision-pro`                | `2134915744523759618` | 1.0.4  |   31 |    6 |    8 | 0 (0)      | 2 Tab / 2 图 / 2 表 / 1 侧栏 / 1 弹框 | 范例（只读页、无 SearchForm）                        |
| 费用管理              | `private-data-management/unit-cost-management`      | `2134901664622718978` | 1.0.6  |   30 |    9 |   16 | 3 (3)      | 3 Tab / 3 表 / 3 侧栏 / 5 弹框        | 评测 JE9（山西新增页）                               |
| 中长期合约管理-分析   | `long-term-trade/contract-management/analysis`      | `2134892251929260034` | 1.0.9  |   25 |    5 |    2 | 1 (1)      | 1 图 / 1 表 / 1 侧栏                  | 范例                                                 |
| 中长期交易复盘        | `trade-check/long-term-trade-check`                 | `2134840528237899777` | 1.0.6  |   19 |    4 |    3 | 1 (1)      | 1 图 / 1 侧栏                         | 范例                                                 |
| 方案对比              | `spot-trade/spot-trade-decision/comparison`         | `2134841216703541250` | 1.0.4  |   19 |    5 |    6 | 0 (0)      | 5 图 / 2 表                           | 范例（缺方案参数无法打开，已迁移页同样如此，不做题） |
| 中长期合约管理        | `long-term-trade/contract-management`               | `2134848773748830209` | 1.0.8  |   18 |    9 |    3 | 1 (1)      | 1 表 / 1 侧栏 / 1 弹框                | 范例                                                 |
| 交易单元信息          | `private-data-management/trading-unit-info`         | `2134899209751113729` | 1.0.7  |   15 |    8 |    8 | 2 (2)      | 2 Tab / 2 表 / 4 弹框                 | 评测 JE2                                             |
| 原始功率预测          | `private-data-management/original-power-prediction` | `2134894902221877249` | 1.0.7  |   15 |    4 |    2 | 1 (1)      | 1 图 / 1 表                           | 评测 JE10（山西新增页）                              |
| 中长期数据            | `trade-check/long-term-data`                        | `2134897377058369537` | 1.0.6  |   13 |    5 |    4 | 1 (1)      | 1 表                                  | 可选评测 JE11（山西新增页）                          |
| 原始数据              | `private-data-management/original-data`             | `2134898315118653441` | 1.0.6  |   12 |    3 |    3 | 1 (1)      | 1 表 / 1 弹框                         | 范例                                                 |
| 复盘报告              | `trade-check/check-report`                          | `2134853062189789185` | 1.0.8  |   11 |    5 |    3 | 1 (1)      | 1 Tab / 1 表 / 1 弹框                 | 范例                                                 |
| 基数管理              | `private-data-management/cardinality-management`    | `2134837227840745473` | 1.0.6  |    7 |    3 |    1 | 1 (1)      | 1 表 / 1 侧栏                         | 评测 JE1（最简基线）                                 |

> 复杂页的表格多数是 `columnsScript` 动态列（结算报表 5 张表全部动态、出力分析准确率明细、中长期交易决策 2 张、费用管理市场加权均价、中长期数据、出清结果分析 3 张），训练/评测时不要因为“原页静态 columns 为空”就以为没有列；业务列名由 prompt 描述。

### 1.3 与陕西 20 页的差异

- **新增页面**：驾驶舱、费用管理、原始数据、原始功率预测、中长期数据、现货交易决策-报量报价、中长期合约管理-分析；「营收总览」在山西叫「中长期持仓总览」（71 元素、3 页签）。
- **没有的页面**：机制电量（陕西有，山西 26 页中没有）。
- **结构变化**：私有数据核对是 3 页签 6 表；出力分析第二页签是「天气分析」；电价分析页签是「统一出清价格 / 节点电价 / 阻塞分析」；结算报表是「预出清账单 / 出清账单」并有嵌套页签；交易单元信息是 2 页签 2 表；中长期交易决策是 3 页签、4 个 SearchForm、6 图 3 表。评测题按山西实际结构重写，不能直接套陕西的页面断言。
- **通用能力**：45 个 SearchForm 均有查询+重置事件；查询字段 120/120 绑定变量；所有页至少有 1 个 autoLoad；Tabs 16/16 有 `defaultActiveKey`；19/22 SideList `autoSelectFirst`。这些是山西数据最值得作为训练正样本的地方。

---

## 2. 语料与参考页索引

### 2.1 取数

- 发布快照：`GET /api/pages/published?env=test&id=<pageId>`（或 `moduleSlug=new-energy-shanxi&path=<path>`）
- 工作副本：`GET /api/pages/detail?id=<pageId>`
- 模块：`moduleId=2134829534765789186`，`env=test`；26 页均已 `published`，页面列表与版本见 §1.2。
- 若后端直连 free-page 库，直接读 `published` 快照；**记录每页 `version`**（如 1.0.7），页面重新发布后刷新 summary 与索引。

### 2.2 参考页索引（P0）

陕西 20 页已建立 `rq_page_index` / `rq_page_logic`，山西 26 页大概率尚未覆盖：

1. `POST /api/knowledge/page-index/list { moduleId: "2134829534765789186" }` 查覆盖。
2. 缺失页面按 `{ pageId, env: "test" }` 调 `page-index/rebuild` 或任务 `page_index_rebuild`，逐页重建 26 页。
3. 验证 `schema_hash` 与当前 `published_version` 对应，`element_types / api_codes / variable_codes / component_count / summary` 非空。
4. 用 §4 的 10 道题面抽样检索，确认能召回相似的山西页面且注入只给 `rq_page_logic` 摘要、不塞整份 schema。

### 2.3 语料导出

导出 shape 与陕西方案 §2.1 相同（`moduleId` / `pages[]`，每页含 `pageId`、`path`、`version`、`prompt`、`schema`、`summary`）。`prompt` 用 §4 题面或产品确认后的描述，**不要直接把 schema 拼成 prompt**。summary 至少包含 `elementTypes`、`apiCount`、`variableNames`、`searchFormCount`、`searchFormEvents`、`autoLoadApiCount`、`tableColumnCounts`、`chartGridCount`、`tabs`。

---

## 3. 记忆规则：只做增量

### 3.1 现状核查（2026-12-23）

- `GET /api/ai/quality/items/stats`：`counts: active 25 / pending 7 / retired 5`；`activeBySource: manual 23、auto-metric 1、auto-eval 1`。
- 陕西 23 条种子中 22 条已在 active（R21「页签面板高度」仍 pending，R20「多页签结构」文案已被后端更新）；**不要重复 POST 陕西的 `seedItems`**。
- 另外有一条已退役的人工规则 `6b0e3764d4a630f3bcfae2d0`：「SearchForm 组件中不需要再增加 Button 了，已经有自带的 Button 了。」只有“不要加 Button”，没有事件、也没有默认渲染；本次用 R24 替代它（或把旧条更新后重新激活，不要两条同时存在）。
- 用 3 条山西题面（§4 的 JE1、JE3、JE10 简化题面）调 `POST /api/ai/quality/items/preview { layer:"act", scene:"page_generate", message }`：
  - 3 次都只返回 **5 条 / 417–469 字**；
  - 命中的是 `ChartPro legendPosition 误用`、`TablePro 空单元格`、`TablePro 高度`、`事件动作类型`、`variableWrites` 等旋转规则；
  - **没有一条关于 SearchForm 的 onSearch/onReset 与首屏默认渲染**；JE1 甚至没有注入 R18，JE3 / JE10 注入了旧 R18（其内容是“重置不要直接重查主列表”）。
  - 原因：`ItemSelector` 只取前 5 条（`maxLessons`）且按 `injectionCount` 轮转，当前 active 规则 25 条。**这说明关键约束必须放进常驻 prompt + 校验，记忆只是补充。**

### 3.2 修改既有规则

只改一条——**R18**（id `6b24d89600aeaf465119dd5c`，当前 active）：

|                | 文本                                                                                                                                           |
| -------------- | ---------------------------------------------------------------------------------------------------------------------------------------------- |
| 现在（有问题） | 表单查询事件先 resetVariable 页码再 callApi；重置事件重置查询变量并重载选项接口，不要直接重查主列表。                                          |
| 建议替换为     | SearchForm 查询事件调列表接口（分页先 setVariable 把 page 置 1）；重置事件先 resetVariable 查询变量再 callApi/refresh 重查，不要只重置不查询。 |

依据：山西 45 个 SearchForm 的 `onReset` **45/45 都会重新取数**（callApi/refresh），44/45 先 `resetVariable`；只有 1 个（基数管理）用 `setVariable+callApi`；旧文案会引导 Agent 生成“重置后页面不刷新”的实现。`onSearch` 45/45 都包含 `callApi`（仅 3/45 会先 resetVariable 页码）。

`PUT /api/ai/quality/items/6b24d89600aeaf465119dd5c`（仅 source=manual 可改），字段在 seed JSON 的 `seedItemUpdates` 里。

### 3.3 新增规则（seedItems，共 3 条）

| seedId | title               | kind         | component  | whenKeywords           | 正文                                                                                                                                                              |
| ------ | ------------------- | ------------ | ---------- | ---------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| R24    | SearchForm 事件绑定 | ACTION       | SearchForm | 查询、重置、按钮       | SearchForm 自带查询/重置按钮，不要另建 Button：事件写在元素 config.events，eventName 用 onSearch/onReset，页面顶层 events 不驱动按钮。                            |
| R25    | 首屏默认渲染        | DATA_BINDING | —          | 查询、默认、首屏、日期 | 首屏默认渲染：查询变量带 defaultValue（日期用 date.today/offset 表达式），查询字段 formItem.name 写「变量.字段」，主接口 autoLoad:true 并按依赖设 autoLoadOrder。 |
| R26    | 多页签查询变量独立  | DATA_BINDING | SearchForm | 页签、查询、变量       | 多页签页面的每个 SearchForm 用独立查询变量（如 checkForm/congForm）并各自配 onSearch/onReset；不要跨页签共用同一组字段，避免切换页签串参数。                      |

可选 R27（`optionalSeedItems`，先不激活）：「默认选中第一项用接口 variableWrites 或 SideList autoSelectFirst:true；Tabs 写 defaultActiveKey，首屏不依赖用户点击。」

写入方式：

```http
POST /api/ai/quality/items
{ "title": "SearchForm 事件绑定", "text": "…", "kind": "ACTION",
  "layers": ["act","plan"],
  "appliesTo": ["page_generate","page_generate_from_plan","page_modify","page_repair"],
  "whenKeywords": ["查询","重置","按钮"], "component": "SearchForm",
  "note": "seed: 新能源山西 26 个页面归纳 2026-12-23（45/45 SearchForm 都有 config.events.onSearch/onReset）" }
```

> 关键词预算提醒：R24/R25 会命中大部分带“查询/日期”的题面，可能与 R2/R3/R18/R16 争抢 5 个槽位。新项 `injectionCount=0` 会在一开始优先，之后按轮转会被挤出；**不要仅靠它们保证生成正确**，务必做 §5 的常驻 prompt + 校验。

### 3.4 写入后必做检查

1. `GET /api/ai/quality/items` 确认 R18 文案已变；R24/R25/R26 均 active；旧 `6b0e3764…2d0` 没有被重复激活（或已被 R24 取代并退役）。
2. 用 §4 的 10 道题面各调一次 `items/preview { layer:"act", scene:"page_generate", message, pageSchema:null }`：
   - 每道应看到 R24 或 R25（至少一道）在 5 条内；
   - `count ≤ 5`、`chars ≤ 1200`、`conflicts = []`；
   - 若被挤掉，按 §3.3 调整 `whenKeywords`（不要把所有新规则都设空关键词）。

---

## 4. 评测题：10 道（`JE1`–`JE10`）+ 2 道可选

以下题面全部是**纯业务需求**，不写组件名和字段路径；`expect` 的键都限定在现有 20 个键内。完整字段（含 `provenance`、`status`、`expectNotes`）见 [`agent-memory-seed-shanxi.json`](./agent-memory-seed-shanxi.json) → `seedCases`。

**建题**：`POST /api/ai/eval/cases/save`，`version` 用当前生效题库版本（建议新建 `v3-2026-12-23`，把陕西 9 题与山西 10 题放一起；或经后端确认直接追加到生效集），`moduleId` 用 `2134829534765789186`，`source=manual`，`status=active`。
`expectNotes` 已为每条断言写明“为什么”——审核时能对上原页事实。

### JE1 基数管理（`2134837227840745473`）

题面：做一个「基数管理」页面：顶部查询区提供选择日期（年份）和查询/重置按钮；左侧为交易单元选择，默认选中第一个交易单元；右侧展示该交易单元的基数管理表格，列为生效月份、更新时间、操作人、是否参与基数。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","SearchForm","DatePicker","SideList","CardPro","TablePro"],"maxChartGrids":0,"minTableColumns":3,"maxTableColumns":5}`

### JE2 交易单元信息（`2134899209751113729`）

题面：做一个「交易单元信息」页面，两个页签「基本信息」「机制参数」。基本信息页签：按交易单元名称查询，卡片顶部有交易单元排序按钮，表格列为序号、交易单元名称、行政区域、类型、额定装机容量（MW）、平均厂用电率（%）、所在节点名称、度电补贴（元/MWh）、操作。机制参数页签：按年月查询，表格列为序号、交易单元名称、机组类型、机制电量比例（%）、年度机制封顶电量（MWh）、机制电价（元/MWh）、综合厂用电率（%）、操作。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","Tabs","Tab","SearchForm","Input","DatePicker","CardPro","TablePro","Button"],"maxChartGrids":0,"minTableColumns":7,"maxTableColumns":10}`

### JE3 私有数据核对（`2134900697391050753`）

题面：做一个「私有数据核对」页面，三个页签「数据进度」「中长期数据核对」「日清算单核对」。数据进度页签：按日期查询，提供上一天、下一天按钮，下面两张卡片分别是日数据进度表和月数据进度表（交易单元、原始功率预测、中长期总加曲线-交易量、省内现货出清-结果查询、上网电量、机组实际发电曲线、省间现货出清、日账单、月账单；月表带操作列）。中长期数据核对页签：按日期查询，提供上一天、下一天按钮，一张卡片里左右并排两张核对表（交易单元、中长期合约电量、中长期总加曲线-交易量、是否一致），另一张卡片是已录入合约表格（交易单元、双边协商、集中竞价、滚动撮合、合同转让、省间合约、基数合约、总计、操作）。日清算单核对页签：按日期查询，提供电量、电价、电费偏差预警比率输入框和上一天、下一天按钮，下面是多场站日清分偏差数据核对表（交易单元、数据类型、预出清、出清）。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePicker","Input","Button","CardPro","TablePro"],"maxChartGrids":0,"minTableColumns":4,"maxTableColumns":10}`

### JE4 结算报表（`2134904788775219202`）

题面：做一个「结算报表」页面，两个页签「预出清账单」「出清账单」。预出清账单：查询区含标的日期、类型、交易单元名称、数据展现形式；卡片顶部有导出数据按钮，下方是带多级分组表头的结算表格（日期、交易单元名称、类型，以及总计、省内直接交易、省内需求侧响应等分组下的电量/电价/电费列）和分页。出清账单：查询区含账单（日账单、月账单、月账单-新分析）、标的日期、类型、交易单元名称；内容随账单切换，展示分析图表、月累详情和账单明细表格，表格分页。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePickerRange","Select","CardPro","TablePro","Pagination","Button","ChartPro"],"maxChartGrids":10,"minTableColumns":6,"maxTableColumns":80}`

### JE5 出力分析（`2134899946988122113`）

题面：做一个「出力分析」页面，两个页签「准确率分析」「天气分析」。准确率分析：查询区含选择日期、数据展现形式；左侧交易单元选择，右侧上方是出力分析卡片（含图表和准确率口径切换：双细则 / 实际出力-原始功率预测），下方是详细数据卡片（导出按钮、明细表格和分页）。天气分析：查询区含选择日期、类型、交易单元选择、数据展现形式；下方是气象分析卡片，内含功率图、天气图和天气控件切换。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePickerRange","Select","SideList","CardPro","ChartPro","TablePro","Pagination","RadioButton","Button"],"maxChartGrids":8,"minTableColumns":4,"maxTableColumns":8}`

### JE6 电价分析（`2134838175715700738`）

题面：做一个「电价分析」页面，三个页签「统一出清价格」「节点电价」「阻塞分析」。统一出清价格：按日期区间查询，可勾选调控后价格，卡片内是电价分析图并带价格口径切换（日前>实时、实时>日前）。节点电价：按日期区间查询并勾选调控后价格，左侧交易单元选择，右侧卡片内是电价分析图和价格口径切换。阻塞分析：按日期查询并勾选调控后价格，提供上月/当月按钮，左侧交易单元选择，右侧包含阻塞分析（日历列表表格：日期、状态、类型）和量价分析图表。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePickerRange","DatePicker","CheckBox","SideList","CardPro","ChartPro","TablePro","RadioButton","Button"],"maxChartGrids":8,"minTableColumns":2,"maxTableColumns":4}`

### JE7 中长期交易决策（`2134858022151401474`）

题面：做一个「中长期交易决策」页面，三个页签「滚动交易决策」「旬交易决策」「月度交易决策」。滚动交易决策：交易日期查询，左侧交易单元选择，右侧卡片内是滚动交易决策图和表格（提供导出数据、交易提醒、图表/表格切换等按钮；表格列为时间段、原始功率预测、持仓电量、可卖量、可买量、日前价格预测、买一、卖一、推荐交易方向）。旬交易决策：标的日期、旬度查询，左侧交易单元选择，右侧包含价格分析、持仓分析、交易决策卡片和明细表格。月度交易决策：标的日期查询，左侧交易单元选择，右侧包含价格分析、持仓分析、交易决策和交易电量统计。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePicker","Select","SideList","CardPro","ChartPro","TablePro","Button"],"maxChartGrids":12,"minTableColumns":3,"maxTableColumns":20}`

### JE8 现货交易决策（`2134890017673850881`）

题面：做一个「现货交易决策」页面：顶部查询区为标的日期和查询/重置，右侧有上一天、下一天、方案对比按钮；左侧交易单元选择；右侧「现货日前申报」卡片内是价格分析图和出力分析图，并带调控后价格、拟合勾选；「推荐方案」卡片顶部有方案列表选择，另有编辑、保存、取消、删除方案、应用至、批量导出按钮，下方方案明细表格列为时段、统一出清价格-日前预测、基数电力分解系数、原始短期功率预测、中长期电力、中长期加权均价、调整系数、申报短期功率预测。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","SearchForm","DatePicker","SideList","CardPro","ChartPro","TablePro","Button","CardSelect","CheckBox"],"maxChartGrids":4,"minTableColumns":7,"maxTableColumns":10}`

### JE9 费用管理（`2134901664622718978`，山西新增页）

题面：做一个「费用管理」页面，三个页签「考核电费」「阻塞分摊电费」「市场加权均价」。前两个页签：按日期区间查询并带查询/重置，左侧交易单元选择、默认选中第一个，右侧卡片表格带分页。考核电费表列为日期、交易单元名称、考核电量(MWh)、考核电价(元/MWh)、考核电费(元)、录入时间、操作；阻塞分摊电费表列为开始使用日期、交易单元名称、度电分摊电价(元/MWh)、操作。市场加权均价页签：按月份查询，左侧交易单元选择，右侧表格列为日期、同类项目市场加权均价(元/MWh)、录入时间、操作。各表支持新增/编辑等操作。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePickerRange","DatePicker","SideList","CardPro","TablePro","Pagination","Button"],"maxChartGrids":0,"minTableColumns":4,"maxTableColumns":8}`

### JE10 原始功率预测（`2134894902221877249`，山西新增页）

题面：做一个「原始功率预测」页面：顶部查询区含选择日期（日期区间）、类型、交易单元选择、数据展现形式和查询/重置；下方第一张卡片是原始功率预测图，带偏差口径切换（风行偏差 / 偏差）；第二张卡片标题「详细数据」，有导出数据按钮，表格列为日期、风行-原始功率预测（MW）、原始功率预测均值（MW）、实际出力（MW）、装机容量（MW）、风行偏差（MW）、偏差（MW），并带分页。
expect：`{"maxErrors":0,"forbidInventedApis":true,"requiredTypes":["PageContainer","SearchForm","DatePickerRange","Select","CardPro","ChartPro","RadioButton","TablePro","Pagination","Button"],"maxChartGrids":4,"minTableColumns":6,"maxTableColumns":8}`

### 可选题（`optionalSeedCases`，`status:"disabled"`）

- **JE11 中长期数据**（`2134897377058369537`）：查询表单 + 卡片内 RadioButton 页签（日滚动后收益表 / 合约汇总表）+ 文件下载按钮 + 表格；expect 要求 `RadioButton`、`TablePro`、`Button`。适合测试“不用 Tabs 而用 RadioButton 切换表格”的页内页签。
- **JE12 私有数据导入**（`2134908880075501570`）：四页签（场站发电数据 / 出清数据 / 中长期数据 / 数据同步日志），每个页签查询 + 左侧交易单元 + 表格 + 模板下载/批量导入（`FileImport`）；适合测试多页签下每个页签独立查询与导入。

> 建议先跑 JE1–JE10；JE11/JE12 视评测预算启用。题面/expect 是**草稿**：如与现有 `cases/keys` 语义或 runner 口径有出入，以现有契约为准并回写本文件/seed JSON。

---

## 5. 专项：SearchForm 查询/重置事件与首屏默认渲染

这一节是本次新增资料里最重要的部分，**不依赖记忆规则轮转也要生效**。

### 5.1 前端真实契约（已在代码里核对）

- `SearchForm` 自己渲染「查询」「重置」按钮（`packages/components/src/Scene/SearchForm/SearchForm.tsx`）：
  - 查询：先校验表单字段，失败不触发；通过后调用组件 `onSearch`；
  - 重置：清空校验后调用 `onReset`；
  - `config.props.resetText` 为空时重置按钮隐藏。
- `FreeRender` 用 `buildEventHandlers(config.events)` 生成 `{ onClick, onSearch, onReset, ... }`，按每个事件的 `eventName` 注册（`packages/components/src/events/dispatcher.ts`）。
- 所以：**组件按钮的查询/重置动作只能写在 SearchForm 元素的 `config.events` 中**，事件名固定为 `onSearch` / `onReset`。写在页面顶层 `events`、写在查询字段或写在子 Button 的 `onClick` 上，都不会驱动内置的查询/重置按钮。
- 数据流：查询字段 `config.props.formItem.name` 写「变量名.字段名」（如 `searchForm.searchTime`）；`onSearch` 调 `callApi`；`onReset` 先 `resetVariable` 再 `callApi`/`refresh`；接口 `requestArgs.args` 引用 `{{ vars.searchForm }}` 或 `spreadArgs` 传整个变量对象。

山西真实页面的最小结构（取自「原始数据」`2134898315118653441`，节选）：

```jsonc
// SearchForm 元素（config.events 是元素配置，不是页面顶层 events）
{
  "type": "SearchForm",
  "config": {
    "props": { "searchText": "查询", "resetText": "重置" },
    "events": [
      { "nickName": "查询事件", "eventName": "onSearch",
        "actions": [
          { "type": "setVariable", "params": { "path": "searchForm.page", "value": 1 } },
          { "type": "callApi", "params": { "apiId": "api_od_detail" } }
        ] },
      { "nickName": "重置事件", "eventName": "onReset",
        "actions": [
          { "type": "resetVariable", "params": { "paths": ["searchForm"] } },
          { "type": "callApi", "params": { "apiId": "api_od_detail" } }
        ] }
    ]
  }
}
// 字段绑定
{ "type": "DatePickerRange", "config": { "props": {
  "formItem": { "label": "选择日期", "name": "searchForm.searchTime" },
  "formWrap": { "type": "daterange", "format": "YYYY-MM-DD", "valueFormat": "YYYY-MM-DD" }
} } }
// 变量默认值（日期表达式，不要写死日期）
{ "name": "searchForm", "type": "object", "defaultValue": {
  "searchTime": ["{{ date.offset(-1,'date') }}", "{{ date.offset(-1,'date') }}"],
  "rich": "singleDay96", "page": 1, "pageSize": 96, "total": 0
} }
// 接口：autoLoad + 排序 + requestArgs/spreadArgs + variableWrites
{
  "id": "api_od_detail", "autoLoad": true, "autoLoadOrder": 10,
  "requestArgs": { "args": {}, "argModes": {}, "spreadArgs": [{ "value": "{{ vars.searchForm }}", "mode": "body" }] },
  "variableWrites": [
    { "variable": "searchForm", "source": "pageSize", "target": "pageSize" },
    { "variable": "searchForm", "source": "page", "target": "page" },
    { "variable": "searchForm", "source": "total", "target": "total" }
  ]
}
```

### 5.2 山西 26 页的数据证据

| 维度                | 事实                                                                                                                                                                                                                                                                                                            |
| ------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| SearchForm 事件     | 45/45 同时有 `onSearch`、`onReset`；`onSearch` 45/45 含 `callApi`；`onReset` 45/45 都会重新取数（`callApi`/`refresh`），44/45 先 `resetVariable`（剩 1 个「基数管理」用 `setVariable+callApi`，无 resetVariable）                                                                                               |
| 查询字段绑定        | 120 个真实输入字段 **120/120** 均有 `formItem.name`（6 个 Condition 条件节点除外，不是输入字段）                                                                                                                                                                                                                |
| 变量默认值          | 182 个变量中 164 个有 `defaultValue`；50 个含 `date.today/offset/startOfMonth/addDays` 表达式；变量类型 object 84、boolean 36、string 28、number 24、array 10                                                                                                                                                   |
| 首屏加载            | 26/26 页至少 1 个 `autoLoad:true` API；共 122/247；`autoLoadOrder` 已用 94 次（常见 0/1/2/3 给选项/单位接口、10/11/12 给主数据接口）；`requestArgs.args` 173 个、`spreadArgs` 23 个、`variableWrites` 49 个；180 个元素带 `config.api.apiId`（ChartPro 64、TablePro 53、SideList 22、Select 20、Pagination 5…） |
| 默认选中 / 默认页签 | SideList 19/22 设 `autoSelectFirst:true`；Tabs 16/16 有 `defaultActiveKey`；根容器 26/26 为 `PageContainer`（showHeader:false、autoContentHeight:true）                                                                                                                                                         |
| 多查询区            | 11 页有多个 SearchForm（电价分析 3、复盘分析 7、私有数据导入 4、费用管理 3、私有数据核对 3、交易单元信息 2 等）；多页签各 SearchForm 基本使用独立查询变量（交易单元信息 2 个页签共用 `searchForm` 对象，但字段不冲突）                                                                                          |

### 5.3 为什么 Agent 生成会反复漏

已核对后端（`../free-code-backend`）的生成链路，有四个具体原因：

1. **`page-schema-guide.md` 的 events 示例没有绑定到 `element.config.events`。** 指南开头把顶层 `events` 标为「页面级事件」，后面又单独给出一段 `"events": [ { "eventName": "onSearch" ... } ]`，没有说明它应该放在 `SearchForm.config.events`，也没有说明 SearchForm 自带查询/重置按钮及其事件名。模型很容易写成页面顶层 events、或根本没写。`page-generate/system.md` 也没有 SearchForm 事件的生成要求。
2. **`SchemaTreeNormalizer` 会删除 SearchForm 内的 Button，但不迁移 Button 的 `onClick` 动作。** 代码逻辑（`free-ai/src/main/java/com/free/ai/semantic/SchemaTreeNormalizer.java`）把任何 `parentId` 指向 SearchForm 的 Button 都视为“内置按钮重复项”直接移除；如果模型把查询/重置动作写在这些 Button 的 `config.events.onClick` 上，动作会随节点一起消失，SearchForm 的 `config.events` 仍然是空的。而且这条规则会误删「上一天/下一天/上月/当月/方案对比」这类合法操作按钮（山西真实页面把它们放在 SearchForm 的 `slots.extra`，如私有数据核对、私有数据导入、电价分析、现货交易决策；normalizer 根本不处理 slots）。
3. **默认渲染在 prompt 里没有硬要求，示例反而鼓励空默认值。** 指南的变量示例是 `{"name":"biz_date","defaultValue":""...}`；`page-generate/system.md` 要求 API 补 `requestArgs`/`variableWrites`，但没有要求查询变量必须有 `defaultValue`、主接口必须 `autoLoad`/按依赖排序、查询字段 `formItem.name` 要绑定；也没有任何生成后校验。模型很容易生成首屏空白的页面。
4. **现有 active 记忆 R18 文案还与真实页面相反。** 它说「重置事件…不要直接重查主列表」，但山西 45/45 的 onReset 都重新取数。它会主动把生成结果推向“重置后不刷新”。另外如 §3.1 所示，5 条注入预算下新增的 SearchForm/默认规则很容易被别的规则挤掉。

### 5.4 必须改的后端点（P0）

1. **常驻 prompt（不是记忆规则）**：在 `common/page-schema-guide.md` 增加「查询表单（SearchForm）与首屏默认渲染」一节，并在 `page-generate/system.md` 加一条硬要求（`page_modify` / `page_repair` 也共享 guide，可一起受益）。建议正文见 **附录 A**。
2. **修 `SchemaTreeNormalizer`**：
   - 只清理名为「查询」「重置」且确实是内置按钮重复项的 Button；**不要删除 SearchForm 下所有 Button**（至少保留「上一天/下一天/上月/当月/方案对比」等业务按钮）。
   - 删除前先读取该 Button 的 `config.events`（`onClick` 的 actions）：若 SearchForm 的 `config.events` 缺 `onSearch`/`onReset`，就把它迁移过去（查询按钮的 actions → `onSearch`，重置按钮的 actions → `onReset`）；不要静默丢事件。
   - 顺带支持/保留 `slots.extra`（当前 normalizer 重建树时不处理 slots，从根到子节点会丢掉或错位）。
3. **生成后校验 / repair**（建议加在正常归一化之后，失败用于 page_repair 或 `warnings`）：
   - 每个 SearchForm 元素必须有 `config.events.onSearch` 与 `onReset`；`onSearch` 至少一个 `callApi`/`refresh`；`onReset` 至少包含 `callApi`/`refresh`（并期望先 `resetVariable`）。
   - 每个查询字段的 `formItem.name` 前缀必须是已声明的 object 变量；这些变量应有默认值（日期类不能用空串/写死日期）。
   - 每个页面至少有 1 个 `autoLoad` 接口或组件 `config.api.apiId` 绑定；主数据接口要么 `autoLoad:true`，要么被表格/图表/SideList 的 `config.api.apiId` 引用；需要排序的依赖用 `autoLoadOrder`。
   - 错误码建议：`SEARCH_FORM_EVENTS_MISSING`、`SEARCH_FORM_FIELD_UNBOUND`、`FIRST_SCREEN_NO_DATA`（先在 repair 链路里使用，再决定是否升为 eval 硬失败）。
4. **补齐评测断言**：现有 `cases/keys` 的 20 个键无法表达“SearchForm 有事件/首屏有数据”。如果暂时不改契约，至少把 `expect` 题面之外的检查放到生成后自检/人工抽查；建议后续新增 `requiredSearchFormEvents` / `firstScreenReady` 两个 observation/eval 断言键，或按 §5.4.3 的检查码输出并纳入 `items/effects`。
5. **更新 R18（§3.2）**；激活 R24/R25（§3.3）；旧退役规则 `6b0e3764…2d0` 不要和新 R24 同时存在。

### 5.5 首屏默认渲染验收清单（可直接做成测试）

生成一个带查询区的页面后，按以下顺序检查：

1. 页面根是 `PageContainer`，`showHeader:false`（26/26 原页如此）；没有额外页头。
2. 每个查询字段 `formItem.name` 形如 `someForm.field`，`variables` 里存在 `someForm`（type=object）且有 `defaultValue`。
3. 查询变量默认值：日期用 `date.today('date')` / `date.offset(...)` / `date.startOfMonth(...)` / `date.addDays(...)`，不能是空串/写死日期。
4. 每个 SearchForm 有 `onSearch`（至少一个 callApi）与 `onReset`（resetVariable + callApi/refresh）；参数用 `vars.xxx` 引用当前变量。
5. 主数据接口 `autoLoad:true` 或被数据组件 `config.api.apiId` 引用；依赖接口（交易单元/下拉）`autoLoadOrder` 排在主数据前（0–3 vs 10–12）；选项接口有 `requestArgs.args` 引用查询变量或 `spreadArgs`（整个对象）。
6. 页面打开后未点击查询时：表格/图表/SideList 有数据；需要“默认选中第一项”的用 `variableWrites` 或 `SideList.autoSelectFirst`；Tabs 有 `defaultActiveKey`。
7. 点击查询 → 表单校验通过后调用接口；填错字段（校验失败）不会触发请求；点击重置 → 变量恢复默认值并重新取数；无控制台报错。

---

## 6. 落地顺序与验收

- **D1**：`page-index/list` 查山西 26 页 → 缺失的 `page-index/rebuild` → 抽 3 道题面验证检索召回。
- **D1**：按 seed 导入 R24/R25/R26；`PUT` 更新 R18；跑 `items/preview` 确认新规则至少一道进入 5 条。
- **D2**：按附录 A 修改 `page-schema-guide.md` / `page-generate/system.md`；修 `SchemaTreeNormalizer` 的 Button 删除逻辑（先迁移事件）；加 §5.4.3 校验。
- **D2**：用 seed 的 `seedCases` 建 JE1–JE10（可选 JE11/JE12）；如果新版本号用 `v3-2026-12-23`，确认旧 case 仍保留。
- **D3**：跑 `lessonMode=off` / `auto` 两轮（`mode=struct`，`repeat=1`），记录 `regression/latest`、`cases/health`、`compare`；重点看 JE1–JE10 的 `usable`、需求符合率与 SearchForm 事件/首屏检查。
- **D4–D5**：按失败项调关键词/阈值/题面；对通过生成但事件/首屏仍有问题的样本回归 §5.5。把 `items/effects` 回写；`cases/health` 持续观察。

**验收指标**：

- `rq_page_index` 覆盖 26/26；schema_hash 与 published_version 一致；
- `items/preview` 的 10 道题面无 conflicts、每道都能看到 R24/R25 至少一条（或常驻 prompt 生效）；
- JE1–JE10 `lessonMode=auto` 的 `maxErrors=0` 通过率 ≥ 基线，需求符合率有提升且无 `regressed`；
- 新增人工抽查：随机 5 页生成结果中 **SearchForm 事件 5/5 存在，首屏默认数据 5/5 有**（这是本次的硬验收，不能用旧的 usable 指标替代）。

---

## 7. 风险与注意

1. **不要只靠记忆规则**：`maxLessons=5`、`chars≤1200`，且按注入次数轮转；SearchForm 事件与首屏默认渲染必须常驻 prompt + 校验（§5.4）。这也是当前实测漏事件的直接原因。
2. **旧 R18 必须换**：不改会持续生成“重置不重查”的页面。
3. **别重复导入陕西 seed**：它们已经是 active；本文件 `seedItems` 只含新增项，`seedItemUpdates` 只改 R18。
4. **动态表头/脚本**：结算报表、出力分析、中长期交易决策、费用管理、中长期数据、出清结果分析的原页表格用 `columnsScript`；`minTableColumns` 等 observe 断言要按生成页的静态 columns 评估，不要按原页脚本逻辑去卡。JE4–JE7 的列数范围给了较宽上限。
5. **隐藏页**：方案对比（缺 targetDate/unitName/unitTenantId 会 500/空）、复盘报告-预览（需 reportId/dateDay）不要作为生成评测题；只做参考页来源。
6. **超预算页**：复盘分析 204 元素/34 接口，超出单次生成预算；首页/驾驶舱依赖大屏素材与绝对定位，不建议首批评测。
7. **山西模块没有 date-switch**：不要生成 `date.segment()`；如后续启用该能力，需要重新核对 26 页和规则。
8. **页面版本漂移**：每次重建索引/导出语料记录 `pageId + version`；评测题面不依赖页面当前 schema。
9. **`componentHit` 的空白页放行**：从空白页生成时 `pageSchema` 为空、组件闸门全放行，所以关键词闸门决定哪些规则会进；R24/R25 的关键词要覆盖题面常见词（查询/默认/首屏/日期/按钮/重置），但别为了让它们被注入而把所有规则关键词都置空。

---

## 附录 A：`page-schema-guide.md` 可粘贴补充（与 `page-generate/system.md`）

> 目标文件（后端仓库）：`free-ai/src/main/resources/prompts/common/page-schema-guide.md`。
> 建议同时加到 `free-ai/src/main/resources/prompts/page-generate/system.md` 的「生成要求」中：
> **查询表单必须带 onSearch/onReset 事件并且首屏可渲染（变量默认值 + 主接口自动加载），详见结构参考中的「查询表单与首屏默认渲染」。**

````md
## 查询表单（SearchForm）与首屏默认渲染

SearchForm 的「查询」「重置」按钮是组件内置的，**不要**再生成名为「查询」「重置」的 Button 子节点。
按钮动作必须写在 **SearchForm 元素自己的 `config.events`**（不是页面顶层 `events`，也不是字段节点）：

- `onSearch`：查询/筛选，必须 `callApi` 调用需要刷新的数据接口（有分页时先用 `setVariable` 把 `page` 置 1）；
- `onReset`：先 `resetVariable` 重置查询变量，再 `callApi` / `refresh` 重新取数（不要只重置不查询）。

```json
"config": {
  "events": [
    { "nickName": "查询事件", "eventName": "onSearch",
      "actions": [{ "type": "callApi", "params": { "apiId": "api_list" } }] },
    { "nickName": "重置事件", "eventName": "onReset",
      "actions": [
        { "type": "resetVariable", "params": { "paths": ["searchForm"] } },
        { "type": "callApi", "params": { "apiId": "api_list" } }
      ] }
  ]
}
```
````

查询字段用 `config.props.formItem.name` 绑定 `变量名.字段名`（如 `searchForm.searchTime`），
变量必须是已声明、`type: "object"` 的变量，且带 `defaultValue`。日期默认值用表达式：

```json
"defaultValue": {
  "searchTime": ["{{ date.offset(-7,'date') }}", "{{ date.today('date') }}"],
  "page": 1, "pageSize": 20, "total": 0
}
```

**首屏默认渲染**（打开页面、不点查询也要有默认数据）：

1. 查询变量有 `defaultValue`（日期不能写死或留空串）；
2. 主数据接口 `autoLoad: true`，或在数据组件上写 `config.api.apiId`（挂载即取数）；
3. 依赖接口用 `autoLoadOrder` 排在主数据前（交易单元/下拉选项 0~~3，主数据图表/表格 10~~12）；
4. 需要默认选中第一项时，用接口 `variableWrites`（如 source `0.unitName` → target `unitNameList.0`）或 `SideList` 的 `autoSelectFirst: true`；
5. `Tabs` 写 `defaultActiveKey`；
6. 查询/重置事件的 `eventName` 必须是 `onSearch` / `onReset`；写错或漏配，页面按钮点击无反应；没有上述默认值/自动加载，首屏是空白。

````

**normalizer 修改提示（伪代码）**：

```java
// 在删除 SearchForm 下重复按钮前：
if (isQueryOrResetButton(button)) {
    String targetEvent = isReset(button) ? "onReset" : "onSearch";
    JsonNode actions = button.path("config").path("events").path(0).path("actions");
    if (actions.isArray() && !actions.isEmpty()) {
        SearchFormEvents.ensureEvent(searchForm, targetEvent, actions);
    }
}
// 只删除“文字/标签是 查询 或 重置”的按钮；上一天/下一天/上月/当月/方案对比 等保留。
// 若删除后 SearchForm 的 config.events 仍缺 onSearch/onReset：
//   warnings.add("SearchForm 缺少查询/重置事件，已跳过内置按钮清理"); // 或触发 repair
````

## 附录 B：导入与验证参考

- seed：`docs/agent-memory-seed-shanxi.json`（与 `agent-memory-seed.json` 同结构；`seedItems` 仅新增，`seedItemUpdates` 更新 R18，`seedCases` 为 JE1–JE10，`optionalSeedCases` 为 JE11/JE12，`checklist` 给生成后校验用）。
- 规则：`POST /api/ai/quality/items`（R24–R27）；`PUT /api/ai/quality/items/6b24d89600aeaf465119dd5c`（R18）；`POST /api/ai/quality/items/preview` 验证注入。
- 评测：`POST /api/ai/eval/cases/save { version, sample: {...} }`；`POST /api/ai/eval/runs/start`；`GET /api/ai/eval/regression/compare`；`GET /api/ai/eval/cases/health`。
- 参考页：`POST /api/knowledge/page-index/rebuild { pageId, env: "test" }`；`GET /api/knowledge/page-index/list?moduleId=2134829534765789186`。
- 页面快照：`GET /api/pages/published?env=test&id=<pageId>` 或 `GET /api/pages/detail?id=<pageId>`。
- 注意：以上路径的“写”操作（创建/更新规则、建题、重建索引）请由后端在确认后执行；本文件只提供待导入数据。
