# Agent 记忆：用已迁移页面提升生成质量方案（给后端）

> **读者**：free-ai / free-knowledge / free-eval 后端
> **日期**：2026-12-18
> **输入资产**：模块「新能源-陕西」（moduleId `2112373170365976578` / slug `new-energy-shaanxi`）已迁移并发布的 20 个页面
> **依据**：现有 Agent 记忆契约（[`前端对接-生成质量-完整版.md`](./前端对接-生成质量-完整版.md)）与生成链路（[`free-code-backend项目技术文档.md`](./free-code-backend项目技术文档.md)）；本文**不新增模型微调**，只复用现有的 `ai_quality_items`（记忆）、`knowledge/exemplars`（范例）、`rq_page_index`（参考页）、`eval/cases`（题库）、`items/effects`（效果裁决）与 `quality/adoption` 链路。

> **2026-12-18 定稿决策**：
> - 标签页契约以 **`Tabs > Tab`** 为准（`Tab` 是运行期结构节点）：生成侧规范化器不再展开 Tab，校验器允许 Tab，提示词与 R20 按此修正；评测题保留 `Tab` 断言。
> - 物料：生成页面时按模块自动注入 `platformResources.materials`；Agent 对话增加只读物料检索工具；Agent 不负责上传/修改物料。
> - 物料按模块映射（`pg_material_space.module_id`）；「风行测控」空间已绑定本模块 `2112373170365976578`。
>   2026-12-18 晚调整：默认空间不再参与模块口径（不可关联），按模块查询/生成只取关联空间。
> - 规则先激活 12 条，其余 11 条保持 `pending`；评测题新建 `v2-2026-12-18` 并激活 9 题。

---

## 0. 一页结论

当前现状（2026-12-16 契约文档记录）：生效记忆 **3 条**、评测题库 **2 道题**且 `usableRate` 恒为 100% 没有区分度。要提升 Agent，最缺的不是更多日志，而是**一批人工验证过的高质量页面**——正好有 20 个：

1. **把它们变成「参考页」**：重建/确认 `rq_page_index` + `rq_page_logic` 覆盖这 20 页。生成前的「参考页面」检索链路已经在（`ReferencePageClient → rq_page_index`），这是最低成本、最高收益的一步。
2. **把它们归纳成「记忆」**：从页面归纳出 **23 条**通用规则（§3，正文已按 ≤120 字写好，可直接写库）。规则是通用的组件/数据/样式约束，不绑定具体页面字段，避免过拟合。
3. **把它们变成「评测题」**：用 9 个页面做 **8+1 道**评测题（§4，prompt 与 `expect` 已给出），补上「一道题永远通过」的空缺；跑 `lessonMode=off` 基线 vs `auto` 对照。
4. **接入现有闭环**：`items/preview` 校验注入、`items/effects` 裁决、`items/refresh` 持续挖掘、`cases/health` 看区分度、`growth/summary` 看线上真实质量；不再新造体系。

**建议排期**：后端 3–5 天完成 §2–§6（语料+索引 0.5 天、23 条规则 0.5 天、9 道题 0.5 天、两次评测与对照 1 天、收尾与报表 0.5 天）。

---

## 1. 资产：20 个已迁移页面

### 1.1 数据概览

20 个页面全部 `published`（test 环境），是**人工逐页对照原系统复刻并验证过**的真实业务页面，不是 AI 产物：

| 指标                         |                                                                                                                                              数值 |
| ---------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------: |
| 页面                         |                                                                                                                                                20 |
| 组件节点（elementsMap 条目） |                                                                                                                                               735 |
| 组件类型                     | 40 种（CardPro 71、Flex 63、Select 62、Text 52、ChartPro 52、Div 51、Button 50、TablePro 44、DataCard 35、SearchForm 33、Condition 29、Tab 26 …） |
| 接口                         |                                                                                                                         162 个（页面级 API 定义） |
| 页面变量                     |                                                                                                                                            110 个 |
| ChartPro                     |                                                                                                                   52 个，**全部**带 `gridsScript` |
| TablePro                     |                                                                                                 44 个（含分组表头、动态列脚本、序号/勾选/操作列） |
| Tab / 多页签页面             |                                                                                                        26 个 Tab，10 个 Tabs（覆盖 7 页签的大页） |
| 事件动作                     |                                              callApi 254 / setVariable 189 / resetVariable 56 / download 18 / refresh 17 / navigate 2 / message 8 |

这些页面覆盖了生成器最容易出错的场景：多页签、查询卡+侧栏+卡片+图表+表格、固定高度卡片内滚动、动态列与结构脚本、表单联动、首屏自动加载依赖顺序、行内编辑、导出、事件动作链。

### 1.2 页面清单与建议用途

| 页面           | path                                                | pageId                | 元素 | 接口 | 变量 | 建议用途                                         |
| -------------- | --------------------------------------------------- | --------------------- | ---: | ---: | ---: | ------------------------------------------------ |
| 首页           | `home`                                              | `2133385192943562753` |   44 |    8 |    1 | 范例（大屏/地图，素材依赖多，暂不做题库）        |
| 交易日历       | `transaction-calendar`                              | `2133402478366601218` |   47 |    4 |    7 | 记忆/范例来源                                    |
| 营收总览       | `long-term-trade/Positon-overview`                  | `2103034169192497154` |   52 |   15 |    4 | 记忆/范例来源（多页签大页）                      |
| 中长期合约管理 | `long-term-trade/contract-management`               | `2133109411654864898` |   15 |    8 |    1 | 记忆/范例来源                                    |
| 中长期交易决策 | `long-term-trade/trade-decision`                    | `2133434836356599809` |   25 |    6 |    5 | **评测题 E7** + 记忆来源                         |
| 电价分析       | `spot-trade/electrovalence-analysis`                | `2133109752660168705` |   26 |    5 |    3 | **评测题 E6** + 记忆来源                         |
| 出力分析       | `spot-trade/output-analysis`                        | `2133108662732525570` |   26 |    6 |    4 | **评测题 E5** + 记忆来源                         |
| 现货交易决策   | `spot-trade/spot-trade-decision`                    | `2133432909044551682` |   53 |   11 |   17 | **评测题 E8** + 记忆来源                         |
| 方案对比       | `spot-trade/spot-trade-decision/comparison`         | `2133427489739583490` |   18 |    5 |    6 | 范例（隐藏跳转页，需要上下文）                   |
| 出清结果分析   | `long-term-trade/clear-analysis`                    | `2133427492923060225` |   61 |    9 |    3 | 记忆/范例来源                                    |
| 中长期交易复盘 | `trade-check/long-term-trade-check`                 | `2133427486744850433` |   19 |    4 |    4 | 记忆/范例来源                                    |
| 复盘分析       | `trade-check/revenue-overview`                      | `2133436689039396866` |  159 |   35 |   22 | 范例（最大页，**高级题库候选**，暂缓）           |
| 结算报表       | `trade-check/final-report`                          | `2131242098366259201` |   27 |    7 |    4 | **评测题 E4**                                    |
| 复盘报告       | `trade-check/check-report`                          | `2133427506760069122` |   11 |    5 |    3 | 评测题（可选，后端接口当前 404，先 struct 模式） |
| 复盘报告-预览  | `trade-check/preview`                               | `2133427509805133825` |   51 |    2 |    3 | 范例（后端接口当前 404，暂不评测）               |
| 私有数据导入   | `private-data-management/private-data-import`       | `2133431499125067777` |   66 |   17 |    6 | **评测题 E9（可选）** + 记忆来源                 |
| 私有数据核对   | `private-data-management/private-data-verification` | `2130935801125150722` |    9 |    3 |    4 | **评测题 E3**                                    |
| 交易单元信息   | `private-data-management/trading-unit-info`         | `2130935800676360194` |   10 |    3 |    5 | **评测题 E2**                                    |
| 机制电量       | `private-data-management/unit-electricity`          | `2130935094695305217` |    9 |    6 |    7 | 评测题（可选）                                   |
| 基数管理       | `private-data-management/cardinality-management`    | `2133427474740752385` |    7 |    3 |    1 | **评测题 E1（最简单基线）**                      |

> **接口 404 说明**：`基数管理`（`neBaseManage/allList`）、`中长期交易复盘`（`neTradeReviewLong/*`）、`复盘报告`（`neDailyReviewReport/dayList`）、`出清结果分析`（`clearResult/*`）、`复盘报告-预览`（`neDailyReviewReport/preview`）这些接口在当前测试网关返回 HTTP 404（接口路径与原项目源码一致，属后端环境未开通）。`mode=struct` 的结构评测不依赖这些接口；`mode=full`（含浏览器渲染）跳过这些页面，或等接口开通后补测。
> **方案对比** 是隐藏跳转页，直接打开因缺两个方案 id 会 500（原站同样如此），只当范例来源，不做评测题。

### 1.3 怎么拿（后端取数）

- 正式快照：`GET /api/pages/published?env=test&id=<pageId>`（或 `moduleSlug=new-energy-shaanxi&path=<path>`），返回 `{ page, module, styleSets, dicts, variables, dataSources }`；其中 `page` 即 `elements / elementsMap / variables / apis / dicts / config / events / styleSetIds`。
- 工作副本：`GET /api/pages/detail?id=<pageId>`（需要权限），与发布快照一致（当前 20 页均已发布 v4–v49）。
- 若后端能直连 free-page 库，直接读 `published` 快照表最省事；关键是**记录每页的 `version`**，页面再发布后重新导出。

---

## 2. 步骤 1：语料与页面索引（P0）

### 2.1 导出语料（一次）

把 20 个页面导出成一份结构化语料（建议存 `ai_memory_corpus` 或本地的 JSON/Parquet，不必对外提供接口）：

```jsonc
{
  "moduleId": "2112373170365976578",
  "moduleSlug": "new-energy-shaanxi",
  "moduleCode": "newEnergyShaanxi",
  "env": "test",
  "exportedAt": "2026-12-18T14:00:00+08:00",
  "pages": [
    {
      "pageId": "2133434836356599809",
      "path": "long-term-trade/trade-decision",
      "name": "中长期交易决策",
      "version": 7,
      "prompt": "（§4.2 的需求描述）",
      "schema": {
        "elements": [],
        "elementsMap": {},
        "variables": [],
        "apis": {},
        "dicts": [],
        "config": {},
        "styleSetIds": null,
      },
      "summary": {
        "elementCount": 25,
        "elementTypes": { "CardPro": 1, "TablePro": 2, "ChartPro": 1 },
        "apiCount": 6,
        "variableNames": ["searchForm", "dayView"],
        "tableColumnCounts": [15, 14],
        "chartGridCount": 2,
        "tabs": ["滚动交易决策"],
      },
    },
  ],
}
```

`summary` 是本方案里几个环节的公共输入：页面索引、按规则频率归纳、评测用例的 `expect` 校验。**`prompt` 必须由产品/前端提供或确认**（见 §4.2 已给 9 条草稿），不要直接把 schema 拼进去。

### 2.2 确保页面索引覆盖这 20 页

生成时的「参考页面」注入来自 `rq_page_index` / `rq_page_logic`（`ReferencePageClient → POST /internal/knowledge/pages/reference`）。文档记录的页面逻辑摘要只有 6 条，**大概率没有覆盖这 20 页**：

1. 用 `POST /api/knowledge/page-index/list` 按 `moduleId=2112373170365976578` 查；或后台 `/admin/knowledge/page-index` 页面按模块筛选。
2. 缺失的用 `POST /api/knowledge/page-index/rebuild { pageId, env: "test" }`（或任务 `page_index_rebuild`, `bizId=pageId`, `moduleId`）逐页重建；确认 20 页在 `rq_page_index` 都有一行，且 `schema_hash` 与当前 `published_version` 对应、`element_types / api_codes / variable_codes / component_count / summary` 非空。
3. 手动验证检索：用 §4.2 的 E1/E4/E6/E7/E8 题面调参考页检索，确认能召回最相似的已迁移页面（如 E6 电价分析召回自己/区块相似页），且注入大小可控（只给 `rq_page_logic` 摘要，不要整份 schema）。

> 说明：`ReferencePageClient` 返回的参考页会在 prompt 里形成 `[同类页面的参考结构]` 段；`growth/summary.knowledge.referencePageHitRate / referencePageUplift` 已有指标，可直接验证这一步的收益。

---

## 3. 步骤 2：把页面归纳成「记忆」（23 条种子规则）

### 3.1 规则清单（正文可直接入库，均为 ≤120 字 RULE）

这些规则从 20 个页面的**共性结构**归纳，是「生成时应当遵守的约束」，不包含具体页面的字段名/业务名词（除作为例子）。建议全部以 `source=manual` 写入（`POST /api/ai/quality/items` 创建即 active），再按 `items/preview` 验证注入闸门与预算；如后端希望先审核，可先写 pending 再 `decide`。

| #   | 规则正文（`text`）                                                                                                                                          | `kind`       | 建议 `component` / `whenKeywords` |
| --- | ----------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------ | --------------------------------- |
| R1  | 页面根容器只用 PageContainer：showHeader:false、autoContentHeight:true、style.height 100%；标题由 Tabs 或卡片标题承担，不要额外加页头。                     | SCHEMA_SHAPE | — / 页面、布局                    |
| R2  | 查询区用 SearchForm；字段直接放其子节点，字段 width 写「标签宽 + 控件宽」（如日期 266px、日期区间 286px），不要设固定 labelWidth。                          | REQUIREMENT  | SearchForm / 查询、搜索、筛选     |
| R3  | SearchForm 的右侧操作按钮（上一天/批量导出等）放 extra 插槽，不要和查询字段一起排在表单区。                                                                 | REQUIREMENT  | SearchForm / 查询、按钮           |
| R4  | 固定高度卡片内的 TablePro/ChartPro 高度用 calc(100vh - 334px)（卡片头 64 + 正文上下 40），不要写死 780px，否则被卡片裁切。                                  | REQUIREMENT  | — / 高度、图表、表格              |
| R5  | 卡片内 TablePro 需要滚动条时必须设高度（style.height 或 props.height）；超出的行由表体内部滚动，不要靠内容撑开卡片。                                        | REQUIREMENT  | TablePro / 表格、滚动             |
| R6  | TablePro 列用 columns[]；序号列 {type:'seq',title:'序号',width:70}，多选列 {type:'checkbox',width:55}。                                                     | PROP_TYPE    | TablePro / 表格、序号、勾选       |
| R7  | TablePro 空单元格默认留空；原业务要 '--' 时显式设 emptyCellText:'--'，不要默认全局填 '--'。                                                                 | PROP_TYPE    | TablePro / 表格                   |
| R8  | 表头需要两行时在列 title 里写 \n（如 '买1\n（价/量）'），不要用 HTML 或压缩列宽硬换行。                                                                     | REQUIREMENT  | TablePro / 表头                   |
| R9  | 卡片用 CardPro：bodyPadding 20px、showHeaderSplitLine:false、maxContentHeight 放宽（长表 4000px 或 none）；不要给卡片外层再写 padding/border。              | REQUIREMENT  | CardPro / 卡片                    |
| R10 | CardPro 头部放工具栏时 title 留空、showSlotHeader:true，把 Flex 工具栏放进 header 插槽；正文不要重复放同一工具栏。                                          | REQUIREMENT  | CardPro / 工具栏、头部            |
| R11 | ChartPro 系列配置写在 gridsScript（返回数组）；每个 grid 给 title 和 unit（双轴 [左,右]），双轴系列用 yAxis:'left'\|'right'。                               | REQUIREMENT  | ChartPro / 图表、系列             |
| R12 | ChartPro 的 yAxisLabelFormat 用 'default' 还原 ECharts 默认刻度；showZoomSlider:false 只关滑块，inside 缩放仍生效。                                         | PROP_TYPE    | ChartPro / 图表、坐标轴           |
| R13 | 页面变量默认日期用 date.today('date') / date.offset(-1,'date') / date.addDays(...) 表达式，不要写死日期字符串；表单字段 name 用「变量名.字段名」。          | DATA_BINDING | — / 日期、默认值、变量            |
| R14 | 被组件绑定的接口必须 autoLoad:true；依赖接口用 autoLoadOrder 排序（单位/列表 -100 起），先查被依赖接口再查引用它的接口。                                    | DATA_BINDING | — / 接口、自动加载                |
| R15 | 接口参数列表在变量为空时回退到依赖接口首项（如 apis.units.data[0].unitName），避免首屏空参请求 400/500。                                                    | DATA_BINDING | — / 接口、参数、空值              |
| R16 | 记住接口返回首项用 variableWrites，source 支持数组下标（'0.unitName'、'0.tenantId'）；不要再用下拉 autoSelectFirst 的 onChange 触发同一接口（会重复请求）。 | DATA_BINDING | — / 接口、默认、第一项            |
| R17 | 事件动作只有 callApi/refresh/setVariable/resetVariable/download/navigate/message；表格行按钮参数用 {{ $event.row.字段 }}。                                  | ACTION       | — / 事件、按钮                    |
| R18 | 表单查询事件先 resetVariable 页码再 callApi；重置事件重置查询变量并重载选项接口，不要直接重查主列表。                                                       | ACTION       | — / 查询、重置、事件              |
| R19 | 颜色一律走样式集 token：不要在组件 style 里写 --vxe-ui-* 颜色变量或十六进制色值（深色模式会失效），仅业务语义色可内联。                                     | REQUIREMENT  | — / 颜色、样式                    |
| R20 | 多页签用 Tabs → Tab（Tab 内直接放内容）；页签标题写在 Tab 的 config.props.label，可选 name/lazy/disabled/closable；不要省略 Tab。                                                                                | SCHEMA_SHAPE | Tabs / 页签、tab                  |
| R21 | TabPanelPage 设 showHeader:false、autoContentHeight:true；页签内容里要固定高度时用 calc(100vh - 230px)。                                                    | SCHEMA_SHAPE | TabPanelPage / 页签               |
| R22 | 交易单元选择用 SideList：title:'交易单元选择'、autoSelectFirst:true；onChange 用 $event.item.raw.tenantId 写变量后再查列表。                                | DATA_BINDING | SideList / 交易单元、侧栏         |
| R23 | CardSelect 的 fieldsJson 传 JSON 字符串（如 '[{"label":"方案收益（元）","field":"monthPromote","suffix":"元"}]'），传数组会被当空值。                       | PROP_TYPE    | CardSelect / 方案、卡片           |

> 表中 `\|` 是 Markdown 转义，实际 `text` 里是 `|`。`layers` 建议统一 `["act","plan"]`、`appliesTo` 建议 `["page_generate","page_generate_from_plan","page_modify","page_repair"]`；是否在 `reason` 层注入由后端按需决定（页面生成主要是 act/plan）。

### 3.2 写入示例

```http
POST /api/ai/quality/items
Authorization: Bearer <token>
Content-Type: application/json

{
  "title": "固定卡片内图表/表格高度",
  "text": "固定高度卡片内的 TablePro/ChartPro 高度用 calc(100vh - 334px)（卡片头 64 + 正文上下 40），不要写死 780px，否则被卡片裁切。",
  "kind": "REQUIREMENT",
  "layers": ["act", "plan"],
  "appliesTo": ["page_generate", "page_generate_from_plan", "page_modify", "page_repair"],
  "whenKeywords": ["高度", "图表", "表格"],
  "component": null,
  "note": "seed: 新能源陕西 20 个迁移页面归纳 2026-12-18"
}
```

- 手动新建即 `active`、无证据、永不自动退役——这适合本批已人工确认的规则。
- 若后端接线人愿意走审核：先以 SQL/内部方式落 `pending`，用 `POST items/{id}/decide {action:"activate"}` 放行。

### 3.3 注入预算与闸门（必须验证）

- 现有约束：单次最多注入 **5 条**、`chars ≤ 1200`（`items/preview` 会返回 `count` / `chars` / `block`）。
- 因此要**按关键词分散**：不要给所有规则都写 `whenKeywords: []`（空 = 不限制）——否则任意生成都可能命中 6~~10 条并挤掉更重要的长规则。建议每条的 `whenKeywords` 按上表只写 2~~3 个业务词（「查询」「表格」「图表」「页签」「接口」「卡片」「高度」「默认」等）。
- 对 §4.2 的 9 条题面各调一次 `POST /api/ai/quality/items/preview { layer:"act", scene:"page_generate", message:"<题面>", pageSchema:null }`：
  - 每条应只命中与题面相关的 3~5 条（不是全部 23 条）；
  - `block` 可读、无互相矛盾（看 `conflicts`）；
  - 如有规则始终不命中（`target.gates` 的 `keyword`/`component` 闸门），调整 `whenKeywords`。
- 首轮建议同时激活 10–12 条，等评测后再逐批启用剩余（每次变更后用 `regression/compare` 对比），避免一次改动太多无法归因。

---

## 4. 步骤 3：用页面建评测题（8 道 P0 + 1 道可选）

### 4.1 建题方式

这些页面是**人工搭的**（不是 AI 生成再改），所以不建议走 `samples/manual → candidates`（那条链路反查 AI 生成记录，找不到就只能派生正向断言）。直接：

```http
POST /api/ai/eval/cases/save
{ "version": "<当前生效题库版本>", "sample": {
  "name": "E1 基数管理",
  "category": "基础页",
  "scene": "page_generate",
  "moduleId": "2112373170365976578",
  "prompt": "……（见 4.2）",
  "source": "manual",
  "provenance": "新能源陕西已迁移页面 2133427474740752385 (test v6)",
  "status": "active",
  "expect": { ... },
  "expectNotes": { "requiredTypes": "……" }
}}
```

- **`prompt` 必须是纯业务需求**：不要写组件类型名（TablePro/ChartPro 等），不要贴 schema/字段路径；页面名按业务写。
- `expect` 的键以 `GET /api/ai/eval/cases/keys` 为准（当前 20 个键里本方案使用：`maxErrors`、`forbidInventedApis`、`requiredTypes`、`forbiddenTypes`、`minTableColumns`、`maxTableColumns`、`minDataCards`、`maxDataCards`、`maxChartGrids`、`requiredSeriesTypes`、`minAnyTypeCount`、`maxAnyTypeCount`）。`requiredApis` / `requiredFields` / `requiredDicts` 等语义由 runner 决定，本方案不强制。
- 注意：**页面级 `pageId` 唯一性约束**是对 `samples`（「一页一题」）而言；本方案直接 `cases/save` 建题，`source=manual`，无需走样本表；如后续也走「页面登记为考题」，注意已被占用的页别再登记。
- 首版阈值给的是**宽松下限**（先保证能测出差距），跑 2 轮后按 `cases/health` 调紧/调松；`too_easy` 的题要加难度（收紧 `min*` 或加 `requiredTypes`），`too_hard` 的题先检查题面是否缺少关键业务信息。
- `expectNotes` 每条都写「为什么」——后端审核候选/人看题时才会知道断言的来源（如「库里该页确有 2 张核对表 → 至少 2 个 TablePro」）。

### 4.2 题面与建议 `expect`（8 道 P0）

**E1 基数管理**（pageId `2133427474740752385`；最简基线）
prompt：做一个「基数管理」页面：顶部查询区提供选择日期（年份）和查询/重置按钮；左侧为交易单元选择，默认选中第一个交易单元；右侧展示该交易单元的基数管理表格，列为生效月份、更新时间、操作人、是否参与基数。
expect：`{ "maxErrors":0, "forbidInventedApis":true, "requiredTypes":["PageContainer","SearchForm","DatePicker","SideList","CardPro","TablePro"], "maxChartGrids":0, "minTableColumns":3, "maxTableColumns":5 }`

**E2 交易单元信息**（pageId `2130935800676360194`）
prompt：做一个「交易单元信息」页面：顶部查询区按交易单元名称搜索；下方卡片顶部放三个操作按钮（全年预计上网电量、结算方式、交易单元排序），下面是交易单元表格，列为序号、交易单元名称、行政区域、类型、额定装机容量、平均厂用电率、所在节点名称、度电补贴、排序和操作，带分页。
expect：`{ "maxErrors":0, "forbidInventedApis":true, "requiredTypes":["PageContainer","SearchForm","Input","TablePro","Button","Pagination"], "maxChartGrids":0, "minTableColumns":8, "maxTableColumns":11 }`

**E3 私有数据核对**（pageId `2130935801125150722`）
prompt：做一个「私有数据核对」页面：页签「数据进度」；顶部查询区选择日期；下方两张卡片分别为日数据进度、月数据进度，各一张核对表格，列为交易单元、原始功率预测、机组实际发电曲线、省内日前出清、省内实时出清、省间现货出清、月账单、操作。
expect：`{ "maxErrors":0, "forbidInventedApis":true, "requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePicker","CardPro","TablePro"], "maxChartGrids":0, "minTableColumns":7, "maxTableColumns":9, "minAnyTypeCount":2 }`
（`minAnyTypeCount:2` 若 runner 语义是「任一类型出现次数」，可换用 `minTableColumns`/`maxDataCards` 等；不确定时删掉该键。）

**E4 结算报表**（pageId `2131242098366259201`）
prompt：做一个「结算报表」页面：两个页签「预结算单」「月结算单」。预结算单：查询区含标的日期、类型、交易单元名称、数据展现形式，右侧有「合并交易单元」开关；卡片顶部有导出数据和批量导出按钮，下方是多种结算项目的分组表头结算表格（电量、电价、电费等列）和分页。月结算单：查询区含标的日期、类型、交易单元名称；上方一张月度趋势图，下方明细表格带导出和分页。
expect：`{ "maxErrors":0, "forbidInventedApis":true, "requiredTypes":["PageContainer","Tabs","Tab","SearchForm","TablePro","Pagination","Button","Switch","ChartPro"], "minTableColumns":12, "maxTableColumns":60, "maxChartGrids":1 }`

**E5 出力分析**（pageId `2133108662732525570`）
prompt：做一个「出力分析」页面：两个页签「准确率分析」「原始功率预测分析」。准确率分析：查询区含选择日期、类型、交易单元选择、数据展现形式；卡片内一块组合图（原始功率预测、实际出力、省内机组预计划结果、装机容量、偏差、准确率），下方「详细数据」卡片含导出按钮、7 列表格和分页。原始功率预测分析：查询区同样四字段加版本，下方一张对比图。
expect：`{ "maxErrors":0, "forbidInventedApis":true, "requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePickerRange","Select","ChartPro","TablePro","Pagination"], "maxChartGrids":6, "minTableColumns":6, "maxTableColumns":8, "requiredSeriesTypes":["line"] }`

**E6 电价分析**（pageId `2133109752660168705`）
prompt：做一个「电价分析」页面：三个页签「用户侧加权均价」「节点电价」「阻塞分析」。用户侧加权均价：查询区选择日期；卡片内电价分析图，含价格口径单选（日前>实时、实时>日前）。节点电价：查询区选择日期，左侧交易单元选择，右侧卡片电价分析图，同样有价格口径单选。阻塞分析：查询区选择日期，左侧交易单元选择，右侧一张阻塞分析日历表格（日期、状态、类型）和一张量价分析图。
expect：`{ "maxErrors":0, "forbidInventedApis":true, "requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePickerRange","SideList","CardPro","ChartPro","TablePro","RadioButton"], "minTableColumns":3, "maxTableColumns":4, "maxChartGrids":8 }`

**E7 中长期交易决策**（pageId `2133434836356599809`）
prompt：做一个「中长期交易决策」页面：页签「滚动交易决策」；顶部查询区为交易日期和交易单元选择；下方卡片头部有日期单选按钮组和导出数据、交易提醒、图表/表格切换按钮；主体为持仓分析和价格分析的双坐标图；下方「市场情况」表格（时段、买1至买5、卖1至卖5、装机-持仓电量、全月装机-持仓电量、分时电量、全月电量等，列头两行显示）。切换到表格视图时展示交易决策明细表（时间段、原始功率预测、持仓电量、敞口电量、日滚动成交电量及均价、日前/实时加权均价、卖一/买一、推荐交易方向等）。
expect：`{ "maxErrors":0, "forbidInventedApis":true, "requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePicker","Select","CardPro","RadioButton","Button","ChartPro","TablePro"], "minTableColumns":12, "maxTableColumns":16, "maxChartGrids":2, "requiredSeriesTypes":["line","bar"] }`

**E8 现货交易决策**（pageId `2133432909044551682`）
prompt：做一个「现货交易决策」页面：顶部查询区为标的日期（默认次日）和查询/重置，右侧有上一天、下一天、方案对比按钮；左侧交易单元选择；右侧「现货日前申报」卡片内是价格分析和出力分析两张图及指标条；「推荐方案」卡片含方案卡片、应用至/批量导出按钮和方案明细表格（时段、用户侧加权价格-日前预测、机制电力、月度发侧均价、原始短期功率预测、中长期电力、中长期加权均价、调整系数、申报短期功率预测），带分页。
expect：`{ "maxErrors":0, "forbidInventedApis":true, "requiredTypes":["PageContainer","SearchForm","DatePicker","SideList","CardPro","ChartPro","CardSelect","TablePro","Button"], "minTableColumns":8, "maxTableColumns":10, "maxChartGrids":2, "requiredSeriesTypes":["line","bar"] }`

**E9 私有数据导入（可选）**（pageId `2133431499125067777`）
prompt：做一个「私有数据导入」页面：四个页签「场站发电数据」「出清数据」「中长期数据」「数据同步日志」；每个页签顶部有查询区和左侧交易单元选择，右侧卡片含工具栏（模板下载/批量导入）和对应数据表格；中长期数据页签查询区支持日期类型、选择日期/日期区间、选择交易、交易周期、导入状态。
expect：`{ "maxErrors":0, "forbidInventedApis":true, "requiredTypes":["PageContainer","Tabs","Tab","SearchForm","DatePicker","SideList","CardPro","TablePro","FileImport"], "minTableColumns":7, "maxTableColumns":10 }`

> 说明：E1–E8 覆盖了「最简表单+表」「侧栏+表」「页签+双表」「页签+复杂分组表+分页」「页签+多图+表」「三页签+侧栏+图+表」「页签+多图+多表+条件切换」「查询卡右侧按钮+方案卡片+图+表」八种典型页型；建议先建这 8 道。`机制电量` / `复盘报告` 可后续补；`首页`（大屏+地图素材）、`复盘分析`（159 元素/35 接口，超出单次生成预算）暂不建议作为首批题。

### 4.3 基线 / 对照运行

1. **基线（无记忆）**：`POST /api/ai/eval/runs/start { "mode":"struct", "caseIds":[E1..E8], "repeat":1, "lessonMode":"off" }`，记录每次的 `regression/latest`（`usableRate`、`requirementRate`）、`cases/health`。
2. **有记忆**：同参数 `lessonMode:"auto"` 再跑一次（如条件允许 `repeat:2` 降方差）。
3. `GET /api/ai/eval/regression/compare?a=<基线runId>&b=<实验runId>` 看 `requirementDelta` / `fixed` / `regressed`；`cases/health?days=30` 看每道题是否 `too_easy` / `too_hard`。
4. 同步验证记忆真的被注入：`items/usages?days=7`（评测流量 `source=eval`）应能看到命中记录；`items/preview` 的 `gates` 可逐条解释未注入原因。
5. 之后真实线上生成（用户流量）用 `growth/summary?days=30&scene=page_&includeEval=false` 看 `errorFreeRate` / `firstPassRate` / `warningRate` / `propTypeRate` 与 `topIssueSignatures` 的 `covered` 下降。

---

## 5. 步骤 4：闭环运营（现有机制，不新造）

**每次评测/上线后**：

- `POST /api/ai/quality/items/effects` 回写规则效果（`effective / no_effect / worse`）；机械自动项变差会自动退役，**人工种子规则不会自动退役**——需要人工定期复核（建议每周一次，看 `items/usages` 与 `verdict`）。
- `POST /api/ai/quality/items/refresh {days}` 继续从 `auto-metric / auto-eval / auto-sample` 挖新规则（这是现状的主要来源，不要停）；新规则与 23 条种子按 `dedupKey` 去重。
- 候选/样本链路继续跑：`samples/manual` + `candidates/generate` 从真实用户页面补「人改差异」题；与 §4.2 手工题并存，注意同 `pageId` 的「一页一题」约束。
- `cases/health` 显示 `too_easy` 的题需要人工加难度；`growth` 窗口默认 30 天、按 `scene=page_` + `includeEval=false` 看线上，不要用 7 天（会得到 0）。
- 若 `rq_page_index` 的参考页检索被启用：每次页面发布后重跑 `page_index_rebuild`（按 `pageId`），保持 `schema_hash` 最新；监控 `referencePageHitRate / referencePageUplift`。

**建议节奏**：每日看 `growth/summary` + `items/usages`；每周跑一次 9 题评测（off/auto 各 1 轮）+ `items/effects` + 复核 pending；每月重导入语料、刷范例池（同需求最多 2 条）并清理无效规则。

---

## 6. 指标与验收

| 阶段       | 指标                                                                         | 目标（首轮）                                     |
| ---------- | ---------------------------------------------------------------------------- | ------------------------------------------------ |
| 语料/索引  | `rq_page_index` 覆盖 20 页                                                   | 20/20，`schema_hash` 与 `published_version` 一致 |
| 记忆注入   | 9 道题面 `items/preview` 命中相关规则                                        | 每題 3–5 条、`chars ≤ 1200`、无 `conflicts`      |
| 结构质量   | 8 题 `lessonMode=auto` 的 `maxErrors=0` 通过率 / `structureRate`             | 不低于基线，目标 ≥ 0.95                          |
| 需求符合   | `regression/compare.requirementDelta`（auto − off）                          | ≥ +0.05（首轮），且无 `regressed`                |
| 可用率     | `usableRate` 与 `cases/health` 区分度                                        | 不再恒为 1.0；`too_easy` ≤ 1/8，`too_hard` = 0   |
| 线上质量   | `firstPassRate` / `warningRate` / `propTypeRate`（30 天，page_，无评测流量） | 相对基线 firstPassRate 上升、warningRate 下降    |
| 采纳率     | `adoption.adoptedRate` / `reportingCoverage`                                 | 逐步提升（先解决覆盖率）                         |
| 记忆有效性 | `items/effects` 的 `effective / no_effect / worse`                           | 生效项不被判 `worse` 的比例 ≥ 80%                |

**验收动作（可逐条打勾）**：语料导出 20 页 → 索引 20 页 → 23 条规则写入且 `items/stats.counts.active` 增加 → `items/preview` 4 个题面无冲突 → 8 道题 `cases/active` 可见 → 两次 run 成功且 `regression/compare` 有 `verdict` → `items/usages` 出现评测命中 → 形成第一份周报。

---

## 7. 风险与注意

1. **规则过载**：单次最多 5 条、1200 字；23 条同时激活但靠关键词筛选。务必用 `items/preview` 检查每题实际命中；必要时减少激活数或合并规则。
2. **规则冲突**：`preview.conflicts` 只报告不阻止注入；注意不要同时存在「空单元格默认 '--'」和「默认留空」这类矛盾（R7 已明确保留后者）。
3. **过拟合**：评测题面不写组件名/schema；规则正文保持通用，不把整页字段清单或页面 id 写进记忆；每次改规则后看 `regressed` 是否新增。
4. **参考页过大**：参考页注入只放 `rq_page_logic` 摘要（elements/apis/bindings/events 的摘要层），不要把整份 20 页 schema 塞进 prompt；监控 token 与上下文预算。
5. **页面版本漂移**：语料按 `pageId + version` 存；页面重发布后刷新 summary/索引；评测题的 expect 不随页面 schema 变（它测的是能力，不是页面本身）。
6. **后端 404 的 5 个页面**：只用于 `struct` 模式评测（不依赖真实接口），`full` 模式跳过（列表见 §1.2 注释）。
7. **人工种子规则不会自动退役**：`source=manual` 的规则 `effects` 只标 verdict 不自动关；需要每周人工复核，否则会留下失效规则。
8. **别把「注入多」当指标**：真正看的是 `adoption` 与失败率的变化；`items/usages` 只能证明被注入，不证明有效。

---

## 8. 后端任务清单（按天）

- [ ] **D1**：导出 20 页语料（§2.1，含 §4.2 的 prompt）；或直读发布快照库。
- [ ] **D1**：`page-index/list` 检查模块 `2112373170365976578`；缺失的 20 页逐一 `page-index/rebuild`；手动验证参考页检索能召回（§2.2）。
- [ ] **D2**：导入 23 条规则（§3，`POST items`），按 §3.3 调 `items/preview` 修关键词；先放行 10–12 条，剩余观察。
- [ ] **D2**：用 §4.2 建 8 道题（`cases/save`，`source=manual`，`expectNotes` 写全）。
- [ ] **D3**：跑基线（off，struct）与实验（auto，struct），记录 `regression/latest`、`cases/health`、`compare`。
- [ ] **D3**：`items/usages` 确认评测命中；`items/effects` 回写裁决。
- [ ] **D4–D5**：根据 `regressed` / `too_easy` / `too_hard` 调整规则与 `expect`；补 E9/机制电量；输出第一份周报模板（`growth/summary`、`cases/health`、`items/stats`、`items/usages`）。
- [ ] 可选：把 20 页加入范例池（`POST /internal/knowledge/exemplars/ingest`，同需求最多 2 条、清洗 prompt）——先做参考页，效果不够再加范例。

---

## 9. 物料库接入（统一方案，2026-12-18 定稿）

物料是永久共享资源（图片 / 图标 / JSON），与 `ai_images`（参考图，7 天 TTL）隔离。
20 个迁移页里「首页」「交易日历」共引用 410 处物料 URL（68 个不同物料），且没有外链；
但生成侧此前看不到物料——`PlatformResourceCatalog` 只有数据源 / 字典 / 变量 / 指标。

### 9.1 归属：按模块映射

- 新增列 `pg_material_space.module_id`（V29）：NULL = 未绑定（默认空间恒为 NULL），非空 = 归属该模块（单值）。
  `风行测控` 空间绑定 `2112373170365976578`；其它模块的物料不会进入本模块生成上下文。
- `POST /api/materials/list` 可选 `moduleId`：返回**关联到该模块的空间**里的有效物料（不含默认空间）；
  不传时保持原行为（全部空间）。物料空间接口返回 `moduleId`，创建/更新可设置（传 0 解除绑定）；
  默认空间拒绝绑定模块。
- 模块侧接口：`GET /api/modules/detail` 返回 `materialSpaceIds`；`POST /api/modules/material-spaces`
  （`{moduleId, spaceIds}`）原子全量替换关联空间（一个模块可关联多个空间，一个空间只属于一个模块）。
  `POST /api/materials/spaces/list {moduleId}` 只返回关联空间。

### 9.2 生成时注入

- free-ai 的 `MaterialCatalogClient` 调 free-page `/api/materials/list`（带 `moduleId`、分页 200），
  只取 `image / icon / json` 且 `url` 含 `/api/materials/asset?` 的物料；
  标签必须完整出现在需求中、名称整名命中或至少共享 2 个 2-gram（避免「交易单元」误命中「交易日历」），
  配额 `icon 6 / image 4 / json 2`（`ai.materials.*`）。
- `PlatformResourceCatalog` 输出 `platformResources.materials[{name,type,url,tags,width,height}]`；
  模块为空、无匹配、上游失败都降级为空列表，不阻塞生成。
- 提示词已改：`page-generate` / `page-generate-from-plan` / `page-modify` 的输入说明与引用约束，
  以及公共 `page-schema-guide.md` 的「素材引用（materials）」节。只允许使用 `materials[].url`，
  禁止编造或外链；常见写入位置：`Image.src/darkSrc`、`CardPro.titleIcon/titleIconDark`、
  `StatValue.icon/iconDark`、`TablePro.columns[].enumOptions[].icon`、
  `Div.style/scopeStyle.backgroundImage`、`MapChart.mapUrl`、`FullscreenButton.iconImage`。

### 9.3 Agent 只读工具

- Python `JavaToolClient.list_materials` → `POST /api/materials/list`（只读，带用户 Authorization）；
  `AgentGraph` 增加 `list_materials` 动作，决策 LLM 可额外返回 `query` 作为检索词；
  摘要最多 20 条（name / type / url / tags）；MCP Server 同样暴露 `list_materials`。
- **不做** Agent 上传/修改物料：需要文件与权限，仍走物料管理页；`ai_images` 参考图链路不变。

### 9.4 验收

- `POST /api/materials/list {moduleId: 2112373170365976578}` → 277 条；不存在模块 → 0 条；
  空间列表里 `风行测控.moduleId` 为该模块。
- 生成一个需要图标/地图的页面时，schema 中只出现 `platformResources.materials` 提供的
  `/api/materials/asset?key=` URL，没有外链图片。

---

## 10. 首轮落地记录（2026-12-18）

已完成：

- **参考页**：`rq_page_index` 20/20、`rq_page_logic` 20/20；5 个代表题面检索 top-1 命中对应页；
  已删除页面「现货交易」的索引行已置 `deleted=1`。
- **规则**：23 条种子全部入库；先激活 12 条（R1/R2/R3/R4/R6/R9/R11/R13/R14/R20/R22/R23），
  其余 11 条（R5/R7/R8/R10/R12/R15/R16/R17/R18/R19/R21）为 `pending`。
  9 个题面 `items/preview`：均 `count=5`、`chars=445`、`conflicts=0`。
  （预览快照相同的首 5 条来自失效/自动项与新规则；生成时按注入次数轮转，后续项会逐步获得注入。）
- **第二轮启用（2026-12-18）**：首轮评测后把 10 条种子规则
  （R5/R7/R8/R10/R12/R15/R16/R17/R18/R19）由 `pending` 启用；
  R21（页签面板高度）仍 `pending` —— 其正文写的是 `TabPanelPage`，与 `Tabs > Tab` 新契约不一致，
  启用前需改写成 Tab 口径。启用后 9 个题面 `items/preview`：均 `count=5`、`chars=394–475`、`conflicts=0`。
  当前台账：`active=25`（12+10 条种子 + 3 条既有）、`pending=7`
  （R21 + 4 条 auto-eval + 2 条 auto-metric）、`retired=5`。
- **评测题**：新建并激活 `v2-2026-12-18`，9 道（E1–E9），`moduleId` 均为 `2112373170365976578`；
  旧 `v1-2026-12-02` 保留为历史。
- **物料**：上述 9.1–9.3 的后端实现与测试完成；`Tabs > Tab` 契约、`eval/case` 字符串 `moduleId` 解析也已修。

**首轮评测（2026-12-18，9 题，`mode=struct`，`repeat=1`）**：

| | 基线 `lessonMode=off` | 实验 `lessonMode=auto` |
|---|---|---|
| runId | `2026-12-18-150241` | `2026-12-18-151443` |
| usable | **7 / 9（78%）** | **8 / 9（89%）** |
| 需求符合率 | **0.879** | **0.932（+0.053）** |
| 失败 | E6 `SCHEMA_SHAPE`（缺 `elementsMap`）、E7 `parseOk=false` | E4 `parseOk=false`（109s，单题复跑 auto 通过） |
| compare | fixed `[E6, E7]`，regressed `[E4]`，`verdict=worse`（规则：只要有 regressed 即 worse） | |

> E4 单独以 `auto` 复跑（`2026-12-18-152731`，1 题）为 `usable=true`、
> `schemaValid=true`、仅 `minTableColumns` 观察项，说明该次回归更像生成长输出解析的偶发失败，
> 而非规则内容导致。复跑与取消的探索 run 结果已清理，趋势里只保留两条正式 run。
> `verdict=worse` 是「任何回归都判 worse」的保守口径，不能据此认定规则有害。
> 实验轮注入到的规则：R1/R2/R3/R4/R6/R9/R11/R13/R14/R20/R22/R23 + 两条既有规则（按注入次数轮转）。
> 评测失败自动生成了 4 条 `auto-eval` 待处理记忆（`validated`/`errors` 来自基线 run，
> `parseOk`/`schema` 来自实验 run），均未激活，等人审。它们最初显示成同一句兜底文案：
> `ItemMinerServiceImpl.evalHint` 没有覆盖 `sse/parseOk/truncated/schema/validated/errors/applySmoke`
> 这 7 个运行期检查码，全部落进 `UNKNOWN_HINT`。已补齐各自可执行的文案，并让
> `refreshDerived()` 把模板更新同步到未经人改过的存量评测项（人改过的不覆盖）；
> 现在 4 条文案互不相同、逐条可判别。注意 `dedupKey` 按检查码分条（`item:eval:<check>`），
> 所以同一根因可能对应 2 条（如 `parseOk` + `schema`），这是口径设计不是重复写入。

待办：

- 观察 `cases/health`（当前 12 道含 v1 的 2 道：3 道 `too_easy`）；针对 E4 的 parse 失败再复跑 1–2 次确认。
- 人审评测失败自动生成的 4 条 `pending` 记忆（文案已区分）；确认哪些值得启用、哪些忽略。
- `items/effects` 回写；物料使用率指标（`materialRefCount` 等）尚未加。
- 前端物料空间编辑页需要展示/编辑 `moduleId`（后端字段已就绪）。

---

## 附录 A：一页数据（给后端做汇总/校验用）

- 模块：`moduleId=2112373170365976578`，`slug=new-energy-shaanxi`，`code=newEnergyShaanxi`；全部页面 `env=test` 已发布。
- 页面接口取数：`GET /api/pages/published?env=test&id=<pageId>`（或 `moduleSlug` + `path`）；写入索引用 `POST /api/knowledge/page-index/rebuild { pageId, env:"test" }`。
- 记忆接口：`POST /api/ai/quality/items`、`POST /api/ai/quality/items/preview`、`GET /api/ai/quality/items/usages`、`POST /api/ai/quality/items/effects`、`POST /api/ai/quality/items/refresh`。
- 评测接口：`POST /api/ai/eval/cases/save`、`GET /api/ai/eval/cases/keys`、`POST /api/ai/eval/runs/start`、`GET /api/ai/eval/regression/latest`、`GET /api/ai/eval/regression/compare`、`GET /api/ai/eval/cases/health`。
- 配套种子数据：[`agent-memory-seed.json`](./agent-memory-seed.json)（20 页清单、23 条 `seedItems`、9 条 `seedCases`，字段与本文一致，可直接脚本读取）。
- 本文的 23 条规则、9 条题面/expect 都是**草稿建议**，后端可先按现有 `cases/keys` 与 runner 语义校对后入库；有出入以现有契约为准并回写本文。
