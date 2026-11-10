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

runner 已实现：[`run-p2-generation-eval.mjs`](./run-p2-generation-eval.mjs)

```bash
# 全量 11 条
node docs/eval/run-p2-generation-eval.mjs

# 单条 / 多条
node docs/eval/run-p2-generation-eval.mjs --only=P2-G01,P2-G02
```

- `page_generate` 直接调 `/api/ai/chat/stream`；
- `page_modify` 先按 `basePageId` 从 `/api/pages/published?id=...&env=prod` 取当前 schema；
- 输出 `p2-generation-baseline-results.json`，含每条 `checks / failed / usage / latency`；
- 失败用例会把 `schema` 一并写进结果，便于定位。

## 4. 当前基线（2026-11-10）

首轮全量：**10/11 通过**。

| 用例 | 结果 |
| --- | --- |
| P2-G01 营收分析页 | PASS |
| P2-G02 持仓明细表 | PASS |
| P2-G03 持仓量价趋势 | PASS |
| P2-G04 营收指标卡 | PASS |
| P2-G05 营收对比标签页 | PASS |
| P2-G06 移动端营收看板 | PASS |
| P2-G07 月度营收对比 | PASS |
| P2-G08 交易单元营收排行 | PASS |
| P2-G09 营收查询页 | PASS |
| P2-G10 极简描述不编造 | PASS |
| P2-G11 页面修改 | FLAKY：首次 `parseOk=false`，单独重跑 PASS |

> `P2-G11` 的失败是模型偶发返回不可解析 JSON，属于生成抖动，不是校验规则问题；下一步需要“解析失败自动重试/修复”。

## 5. 已知缺口

- `P2-G06`：Schema 通过，但移动端视觉/断点没有真正验证；
- `P2-G11`：JSON 修复已加；多次回归 1 次通过、1 次 `validated/errors`，结构校验仍有偶发问题，需看 `validation` 明细；
- `P2-G09`：表格列数已由补齐器压到 8 列，但列选择还是启发式；
- `P2-G10`：允许 warnings，但要求不编造接口/字段；
- **应用烟测未执行**：所有 `mustApply` 目前只记为 `not-run`，下一步接 console / ECharts / 截图。

## 6. 下一步

1. 应用烟测：生成 → 应用 → console / ECharts / 截图；
2. 组件契约与 childTypes 中间层继续补；
3. 多次回归 G11，确认 JSON 修复是否把偶发失败压下去；
4. 用真实需求替换/新增用例。

