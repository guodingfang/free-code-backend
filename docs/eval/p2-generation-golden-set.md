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

## 4. 当前基线（2026-11-11）

模型选型有抖动，基线不是稳定定值：最近一次 **live 全量 11/11**；G08 仍有较高漂移，但本次结构/绑定通过。

| 用例 | 最近一次 | 说明 |
| --- | --- | --- |
| P2-G01 营收分析页 | PASS | |
| P2-G02 持仓明细表 | PASS | |
| P2-G03 持仓量价趋势 | PASS | 已兼容 ColumnChart/LineChart |
| P2-G04 营收指标卡 | PASS | |
| P2-G05 营收对比标签页 | PASS | |
| P2-G06 移动端营收看板 | PASS | |
| P2-G07 月度营收对比 | PASS | 缺 line 时已从参考图补齐 |
| P2-G08 交易单元营收排行 | PASS | 本次出了 TablePro，但漂移分较高 |
| P2-G09 营收查询页 | PASS | 表格列数已压到 8 列 |
| P2-G10 极简描述不编造 | PASS | |
| P2-G11 页面修改 | PASS | JSON 修复 + 重新生成兜底生效 |

> G08 属于模型选型抖动：排行页有时只出图表、有时出表格；G03/G07/G09 已修复。

> 最新 live 产物：[`live/2026-11-11-run3/`](./live/2026-11-11-run3/)  
> 历史基线：[`live/2026-11-11/`](./live/2026-11-11/)、[`live/2026-11-11-run2/`](./live/2026-11-11-run2/)

## 5. 应用烟测（11 条）

脚本：[`run-p2-apply-smoke.mjs`](./run-p2-apply-smoke.mjs)

流程：生成 → 创建临时页面 → 写入 Schema → 签发票据 → 打开编辑器 → 收集 console / ECharts / 异常 → 截图 → 删除临时页面。

当前结果：**11/11 PASS**。

| 用例 | 场景 | 组件数 | canvas | 结果 |
| --- | --- | --- | --- | --- |
| P2-G01 营收分析页 | page_generate | 13 | 1 | PASS |
| P2-G02 持仓明细表 | page_generate | 7 | 0 | PASS |
| P2-G03 持仓量价趋势 | page_generate | 6 | 1 | PASS |
| P2-G04 营收指标卡 | page_generate | 5 | 0 | PASS |
| P2-G05 营收对比标签页 | page_generate | 14 | 0 | PASS |
| P2-G06 移动端看板 | page_generate | 7 | 1 | PASS |
| P2-G07 月度营收对比 | page_generate | 5 | 1 | PASS |
| P2-G08 交易单元排行 | page_generate | 6 | 2 | PASS |
| P2-G09 营收查询页 | page_generate | 9 | 0 | PASS |
| P2-G10 极简描述 | page_generate | 20 | 0 | PASS |
| P2-G11 页面修改 | page_modify | 25 | 1 | PASS |

汇总：[`p2-apply-smoke-summary.json`](./p2-apply-smoke-summary.json)  
G01 截图：[`p2-apply-smoke.png`](./p2-apply-smoke.png)  
G11 截图：[`p2-apply-smoke-p2-g11.png`](./p2-apply-smoke-p2-g11.png)

已知 warning（不影响 PASS）：

- `[DataEngine] ...`：当前环境没有 `newEnergyShaanxi` 业务服务，登录态/404 都可能出现；
- 网络超时：同上，业务接口不可达。

前端修复已验证：本轮 11 条应用烟测中 `class`、ECharts 尺寸、DataEngine 控制台错误均为 **0**。

## 6. 已知缺口

- `P2-G06`：本轮只验证 Schema/应用烟测，移动端断点/密度**暂不纳入范围**；
- `P2-G11`：JSON 修复 + 重新生成兜底已加，最近 3/3 通过，仍需多次回归；
- `P2-G09`：表格列数已由补齐器压到 8 列，但列选择还是启发式；
- `P2-G10`：允许 warnings，但要求不编造接口/字段；
- 应用烟测已覆盖 11 条，前端 `class/ECharts/DataEngine` warning 已清零；
- G07 应用烟测有偶发“只出表格、图表未渲染”，重跑可通过。

## 7. CI 门禁与漂移

### CI 门禁

```bash
node docs/eval/ci-gate.mjs
```

读取：

- `p2-generation-baseline-results.json`
- `p2-apply-smoke-summary.json`
- `p2-gate-policy.json`

当前策略：Schema ≥8/11、parseOk ≥90%、validation errors = 0、应用烟测 ≥10/11、P95 ≤180s、平均 token ≤60k。不通过时非 0 退出。

CI workflow：[`../../.github/workflows/p2-eval.yml`](../../.github/workflows/p2-eval.yml)

### 漂移检测

```bash
node docs/eval/drift.mjs \
  --baseline=docs/eval/drift-fixtures/base.json \
  --current=docs/eval/drift-fixtures/current.json
```

输出：

- `breaking`：接口/数据源被移除、sourceType 变化；
- `warning`：组件/字段/childTypes/series/表格列变化；
- `info`：元素数量、样式 key 数量变化；
- `driftScore`：0–1，越高变化越大。

`--fail-on=breaking` 时只有 breaking 会非 0 退出。Live gate 默认只输出 drift 报告，严格模式用 `--drift-fail-on=breaking`。

首轮真实对比（`live/2026-11-11` → `live/2026-11-11-run2`）：

- stable 8/11；
- G08 breaking 2：接口/ChartPro 变化；
- G10 breaking 1：`schedule_select_tree` 移除；
- 其余 warning 多为表格列/组件选型变化。

已知不稳定用例：`P2-G08`、`P2-G10`。它们在 `p2-drift-policy.json` 的 `allowBreakingCases` 中，默认只记为 `knownBreaking`，不阻断；严格模式 `--drift-fail-on=breaking` 会忽略白名单。

第二次对比（`run2` → `run3`）：stable 10/11、breaking 0；G08 driftScore 0.667，仍是高漂移但不阻断。

### live 全量门禁

```bash
node docs/eval/live-gate.mjs
```

依次执行：

1. 健康检查：free-page / free-ai / free-knowledge / 编辑器；
2. 11 条 Schema 生成；
3. 11 条应用烟测；
4. 汇总后跑 `ci-gate.mjs`。

CI workflow：[`../../.github/workflows/p2-live-eval.yml`](../../.github/workflows/p2-live-eval.yml)

需要 self-hosted runner 上已有服务与编辑器；`schedule` 每天 02:00 北京时间。

跑完可以加 `--alert`，调用 free-ai 的 `/api/ai/eval/alert/run` 发飞书/Webhook 告警；需要先配置 `AI_EVAL_ALERT_WEBHOOK`。

## 8. 下一步

1. 前端修 `class` / `dicts` / ECharts / DataEngine；
2. 把 live 全量跑接进 nightly；
3. 用真实需求替换/新增用例；
4. 进入 P2-1 漂移看板/告警。

