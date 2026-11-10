# P2 生成质量黄金集（草稿）

> 2026-11-10 · 文件：[`p2-generation-golden-set.json`](./p2-generation-golden-set.json)
> 用途：P2-0 生成质量回归基线，覆盖“业务描述 → 页面结构 / 资源绑定 / 字段映射 / 应用渲染”。

## 1. 覆盖范围

共 11 条，全部基于 `营收总览` 模块（moduleId `2112373170365976578`）：

| ID | 场景 | 重点验证 |
| --- | --- | --- |
| P2-G01 | 营收分析页 | 3 指标卡 + 一柱一线 + 明细表 + 3 个业务接口 |
| P2-G02 | 持仓明细表 | 筛选 + 表格 + 分页，不出指标卡/图表 |
| P2-G03 | 持仓量价趋势 | 只出图表，`ce` 柱 + `cap` 线 |
| P2-G04 | 营收指标卡 | 3 张卡、`overviewData`、`REV_*` 指标 |
| P2-G05 | 营收对比标签页 | `Tabs > Tab > TabPanelPage` 中间层 |
| P2-G06 | 移动端营收看板 | 指标卡/图表/表格 + 默认样式 |
| P2-G07 | 月度营收对比 | 图表 + 表格，不出指标卡 |
| P2-G08 | 交易单元营收排行 | 交易单元数据源 + 表格 |
| P2-G09 | 营收查询页 | 只筛选 + 表格，不出指标卡/图表 |
| P2-G10 | 极简描述 | “做一个营收页面”不编造接口/字段 |
| P2-G11 | 页面修改 | 在现有营收总览上增加一个指标卡 |

## 2. 判定字段

| 字段 | 含义 |
| --- | --- |
| `requiredTypes` | 必须出现的组件类型 |
| `forbiddenTypes` | 不允许出现的组件类型（如 SearchForm 下的 Button） |
| `childRules` | 父子嵌套约束，支持 `forbidden:true` |
| `requiredApis[].urlContains` | 按接口 URL 片段匹配 |
| `requiredDataSources` | 必须引用的数据源 code |
| `requiredDicts` | 必须引用的字典 |
| `requiredVariables` | 必须定义的页面变量 |
| `requiredFields` | 至少出现在一个元素的 `config.props` 或变量默认值中 |
| `requiredMetrics` | Plan `metricCodes` 或生成 warnings 中出现 |
| `requiredSeriesTypes` / `forbiddenSeriesTypes` | 图表序列类型，禁止 `column` |
| `maxChartGrids` | 图表 grid 数量上限 |
| `min/maxDataCards` | 指标卡数量 |
| `min/maxTableColumns` | 表格列数 |
| `maxErrors` / `maxWarnings` | 校验阈值 |
| `mustValidate` | 必须 `validated=true` |
| `mustApply` | 需要应用烟测（console / ECharts / `class`） |

## 3. 当前基线怎么跑

runner 还没写（下一步做），先手工/半自动跑：

1. 启动 free-ai / free-page / free-knowledge；
2. 对每条 `prompt` 调 `POST /api/ai/chat/stream`（`scene=page_generate`）；
3. 记录：
   - `done.result.parseOk / validated / errors / warnings / repairRounds / truncated`；
   - `schema.apis / variables / dicts / elementsMap`；
   - 应用后 console error、ECharts warning、空白图表；
4. 按 `judging` 逐条判定，输出 `passed / failed / known-gap`。

> `P2-G11` 是 `page_modify`，需要先读取 `basePageId=2103034169192497154` 的当前 schema；当前 runner 尚未支持。

## 4. 已知缺口

- `P2-G05`：`Tabs > TabPanelPage` 缺 `Tab` 时当前只会“提升子节点”，不会自动补中间层，预计不通过；
- `P2-G06`：当前只有桌面默认样式，没有移动端断点/密度 preset；
- `P2-G10`：允许 warnings，但要求不编造接口/字段；
- `P2-G11`：修改场景 runner 未实现。

## 5. 下一步

1. 跑一遍 11 条基线，标记 `passed / failed / known-gap`；
2. 写 runner（支持 `page_generate` / `page_modify`、字段匹配、childRules、apply smoke）；
3. 根据失败项决定先修 P2-0 的哪一项。
