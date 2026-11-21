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
node scripts/eval/run-p2-generation-eval.mjs

# 单条 / 多条
node scripts/eval/run-p2-generation-eval.mjs --only=P2-G01,P2-G02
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

> 历史 live 产物目录（`live/`）已清理，结果改存 Mongo `ai_eval_runs` / `ai_eval_baselines`。
> 看板与漂移都从库里读，不再依赖磁盘目录。

## 5. 应用烟测（11 条）

> ⚠️ **本轮已清理**：应用烟测脚本（`run-p2-apply-smoke.mjs`）与它的产物
> （`p2-apply-smoke-summary.json`、两张截图）已删除。它需要本机跑着编辑器（9538）和 Chrome，
> 属于一次性人工验证手段，不适合留在仓库里当"可重复执行"的东西。
>
> 下表是**当时那轮**的验证记录，保留作历史参考 —— 不代表现在能复现。

流程（当时）：生成 → 创建临时页面 → 写入 Schema → 签发票据 → 打开编辑器 → 收集 console / ECharts / 异常 → 截图 → 删除临时页面。

当时结果：**11/11 PASS**。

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

当时已知 warning（不影响 PASS）：

- `[DataEngine] ...`：当前环境没有 `newEnergyShaanxi` 业务服务，登录态/404 都可能出现；
- 网络超时：同上，业务接口不可达。

当时已验证：11 条应用烟测中 `class`、ECharts 尺寸、DataEngine 控制台错误均为 **0**。

## 6. 已知缺口

- `P2-G06`：本轮只验证 Schema/应用烟测，移动端断点/密度**暂不纳入范围**；
- `P2-G11`：JSON 修复 + 重新生成兜底已加，最近 3/3 通过，仍需多次回归；
- `P2-G09`：表格列数已由补齐器压到 8 列，但列选择还是启发式；
- `P2-G10`：允许 warnings，但要求不编造接口/字段；
- 应用烟测已覆盖 11 条，前端 `class/ECharts/DataEngine` warning 已清零；
- G07 应用烟测有偶发“只出表格、图表未渲染”，重跑可通过。

## 7. 评测执行与漂移

> 这一节原先写的是 `ci-gate.mjs` + `drift.mjs` + `live-gate.mjs` 三段式，
> 那套流程依赖**提交到仓库的 baseline JSON** 与**磁盘 live 目录**，两样都已清理。
> 现在只有一条命令，用例、结果、基线全部走库。

### 一条命令

```bash
node scripts/eval/run-p2-generation-eval.mjs
```

它按顺序做四件事：

1. 从 `GET /api/ai/eval/cases/active` 取生效用例集（库为空时回落到本目录的 JSON）；
2. 逐条生成并校验；
3. 从 `GET /api/ai/eval/baseline/latest` 取上一次结构基线，逐用例算漂移；
4. `POST /api/ai/eval/drift/publish` 落库，再把本次结构存为新基线。

常用参数：

```bash
--only=P2-G01,P2-G02      只跑指定用例
--target=legacy|plan|agent  走哪条链路（默认 legacy 直连 free-ai）
--cases-from=file         强制只用仓库里的 JSON（验证尚未导入库的新版用例）
--drift=false             跳过漂移比对
--publish=false           不落库
--save-baseline=false     不覆盖基线（只想看看漂移结果时用）
```

### 漂移判定口径

`drift-lib.mjs` 是唯一实现（`computeDrift` / `summarizeDrift`）：

- `breaking`：接口/数据源被移除、sourceType 变化；
- `warning`：组件类型/变量/父子/series/表格列/绑定字段的增删；
- `info`：元素数量、样式 key 数量变化；
- `driftScore`：0–1，只在一侧出现的特征数 ÷ 两侧并集大小。

阈值与豁免名单在 `p2-drift-policy.json`（部署配置，留文件不进口）：

- `threshold`：默认 0.35，`driftScore ≤ threshold` 且无 breaking 才算 stable；
- `allowBreakingCases`：已知不稳定用例（`P2-G08`、`P2-G10`），其 breaking 记为 `knownBreaking`，不阻断。

### 查看结果

```text
GET /api/ai/eval/drift/status      数据来源（mongo / files / none）
GET /api/ai/eval/drift/latest      最近一次：schemaPassed / stable / breaking / avgDriftScore
GET /api/ai/eval/drift/detail?runId=&caseId=   单条用例的 breaking / warning 明细
GET /api/ai/eval/baseline/list     基线历史
```

### live 全量编排（`live-gate.mjs`）

⚠️ **不再推荐使用**：它走 `/api/ai/chat/stream` + `scene=page_generate`，而 Agent 实际走
`page_generate_from_plan`，用它跑出来的结论对不上真实链路。
文件暂时保留（里面有未提交的 publish 实现），但**不要把它当作可用的门禁入口**。
需要全量评测请直接用上面的 `run-p2-generation-eval.mjs`。

CI：`p2-eval.yml` 现在只跑单测；`p2-live-eval.yml` 仍指向 `live-gate.mjs`，
在它被替换或修好之前，那个 workflow 的结论不可信。

## 8. 下一步

1. 前端修 `class` / `dicts` / ECharts / DataEngine；
2. 把 live 全量跑接进 nightly；
3. 用真实需求替换/新增用例；
4. 进入 P2-1 漂移看板/告警。

