# 电力交易 · 中长期分析：AI 动态搭建全流程示例

> 状态：**方案演示稿（未实现）**
> 对应设计：`docs/需求文档与AI动态搭建-架构选型分析.md` §5「先规划、再生成」
> 说明：文中所有 ID、接口路径、组件类型均为演示用，实际以组件注册表与 `pg_data_source` 为准。
> 最后更新：2026-11-03

---

## 目录

- [0. 前置状态（P0 已完成）](#0-前置状态p0-已完成)
- [1. 用户输入](#1-用户输入)
- [2. 意图解析](#2-意图解析规则优先约-12s)
- [3. 检索](#3-检索mysql-ngram--qdrant约-09s)
- [4. LLM #1 产出 PagePlan](#4-llm-1-产出-pageplan约-22s)
- [5. Plan 确定性校验](#5-plan-确定性校验约-02s)
- [6. 用户确认（人机协同点）](#6-用户确认人机协同点)
- [7. LLM #2 生成 PageSchema](#7-llm-2-生成-pageschemassess约-78s)
- [8. 确定性校验 → 修复](#8-确定性校验--修复约-04s--31s)
- [9. 前端渲染](#9-前端渲染)
- [10. 保存与回流](#10-保存与回流)
- [本次耗时](#本次耗时)
- [这个模拟暴露的边界](#这个模拟暴露的边界)

---

## 0. 前置状态（P0 已完成）

**已入库的需求文档**（`rq_document` id=501，v3）：

```markdown
# 电力交易中长期分析需求 v1.2

## 2. 指标定义
| 指标 | 口径 | 单位 |
| M001 合约电量 | 当月已签中长期合约电量合计（双边+集中竞价） | MWh |
| M002 成交均价 | 成交金额 / 成交电量 | 元/MWh |
| M003 签约率 | 已签电量 / 计划电量 | % |
| M004 履约率 | 实际执行电量 / 合约电量 | % |
| M005 偏差电量 | 实际用电量 - 合约电量 | MWh |

## 3. 数据来源
- M001/M002/M005：中长期合约月度汇总接口
- M003：月度计划电量接口
- M004：履约执行接口

## 5. 验收要求
页面首屏 3s 内可见；支持按月份、交易品种、地区筛选；明细可导出。
```

**已切块**（`rq_chunk`）：

| chunkId | heading_path | 类型 |
| --- | --- | --- |
| 7001 | 2. 指标定义 | metric_def |
| 7002 | 3. 数据来源 | requirement |
| 7003 | 5. 验收要求 | acceptance |

**指标已绑定数据源**（`rq_metric` + `rq_metric_datasource`）：

| 指标 | 数据源 | 字段映射 | calc_mode |
| --- | --- | --- | --- |
| M001 合约电量 | `ds_contract_monthly` (9001) | `contractQty` | remote |
| M002 成交均价 | `ds_contract_monthly` (9001) | `avgPrice` | remote |
| M003 签约率 | `ds_plan_monthly` (9002) | `signRate` | remote |
| M004 履约率 | `ds_execution` (9003) | `fulfillRate` | remote |
| M005 偏差电量 | `ds_execution` (9003) | `deviationQty` | remote |

> `calc_mode` 与 `source_type` 是后期「指标 / 公式服务」的预留口子：本期只记录语义，不实现执行。接入方式见架构文档 §3.6。

**组件契约（示例假设已补齐）**：`metric-card`、`line-chart`、`bar-chart`、`pie-chart`、`data-table`、`filter-bar`。事实源是 free-page 的 `pg_component` + Mongo `component_schemas`（整份前端描述符，AI 侧按 `attrs` 派生 props 契约）；`rq_component_capability` 只是检索用同步副本。校验读 free-page，检索读副本。

---

## 1. 用户输入

> 帮我做一个电力交易中长期分析的页面，按月看合约电量、成交均价、签约率和履约率，能按交易品种和地区筛选，最后给一个月度明细表。

---

## 2. 意图解析（规则优先，约 1.2s）

```json
{
  "analysisType": "trend+composition",
  "timeRange": {"type": "relative", "value": "last_12_months"},
  "dimensions": ["month", "tradeType", "region"],
  "moduleHint": "电力交易",
  "explicitMetrics": ["M001", "M002", "M003", "M004"],
  "explicitViews": ["table"]
}
```

---

## 3. 检索（MySQL ngram + Qdrant，约 0.9s）

```json
{
  "chunks": [
    {"chunkId": "7001", "score": 0.91, "heading": "2. 指标定义"},
    {"chunkId": "7002", "score": 0.84, "heading": "3. 数据来源"},
    {"chunkId": "7003", "score": 0.62, "heading": "5. 验收要求"}
  ],
  "metrics": ["M001", "M002", "M003", "M004", "M005"],
  "dataSources": ["9001", "9002", "9003"],
  "dicts": ["tradeType", "region"],
  "similarPages": [
    {"pageId": "1001", "name": "电力交易日报", "score": 0.77}
  ]
}
```

---

## 4. LLM #1 产出 PagePlan（约 22s）

```json
{
  "planVersion": "1.0",
  "intent": {
    "summary": "按月分析中长期合约的签约、成交与履约情况",
    "analysisType": "trend+composition",
    "timeRange": {"type": "relative", "value": "last_12_months"},
    "dimensions": ["month", "tradeType", "region"]
  },
  "page": {"pageName": "电力交易中长期分析", "moduleId": "101", "layout": "grid-12"},
  "sections": [
    {"key": "s1", "elementId": "el_plan_s1", "title": "合约电量",
     "componentType": "metric-card", "layout": {"span": 3, "order": 1},
     "props": {"metricCode": "M001", "unit": "MWh"},
     "data": {"mode": "dataSource", "dataSourceId": "9001", "fieldMapping": {"value": "contractQty"}},
     "citations": [{"chunkId": "7001", "documentId": "501", "heading": "2. 指标定义"}]},
    {"key": "s2", "elementId": "el_plan_s2", "title": "成交均价",
     "componentType": "metric-card", "layout": {"span": 3, "order": 2},
     "props": {"metricCode": "M002", "unit": "元/MWh"},
     "data": {"mode": "dataSource", "dataSourceId": "9001", "fieldMapping": {"value": "avgPrice"}},
     "citations": [{"chunkId": "7001"}]},
    {"key": "s3", "elementId": "el_plan_s3", "title": "签约率",
     "componentType": "metric-card", "layout": {"span": 3, "order": 3},
     "props": {"metricCode": "M003", "unit": "%"},
     "data": {"mode": "dataSource", "dataSourceId": "9002", "fieldMapping": {"value": "signRate"}},
     "citations": [{"chunkId": "7001"}]},
    {"key": "s4", "elementId": "el_plan_s4", "title": "履约率",
     "componentType": "metric-card", "layout": {"span": 3, "order": 4},
     "props": {"metricCode": "M004", "unit": "%"},
     "data": {"mode": "dataSource", "dataSourceId": "9003", "fieldMapping": {"value": "fulfillRate"}},
     "citations": [{"chunkId": "7001"}]},
    {"key": "s5", "elementId": "el_plan_s5", "title": "合约电量月度趋势",
     "componentType": "line-chart", "layout": {"span": 8, "order": 5},
     "props": {"xField": "month", "yField": "contractQty", "series": "tradeType", "smooth": true},
     "data": {"mode": "dataSource", "dataSourceId": "9001",
              "params": {"granularity": "month"}, "metricCodes": ["M001"]},
     "citations": [{"chunkId": "7001"}, {"chunkId": "7002"}]},
    {"key": "s6", "elementId": "el_plan_s6", "title": "交易品种结构",
     "componentType": "pie-chart", "layout": {"span": 4, "order": 6},
     "props": {"groupField": "tradeType", "valueField": "contractQty"},
     "data": {"mode": "dataSource", "dataSourceId": "9001", "metricCodes": ["M001"]},
     "citations": [{"chunkId": "7001"}]},
    {"key": "s7", "elementId": "el_plan_s7", "title": "月度明细",
     "componentType": "data-table", "layout": {"span": 12, "order": 7},
     "props": {"columns": ["month", "tradeType", "contractQty", "avgPrice", "signRate", "fulfillRate"]},
     "data": {"mode": "dataSource", "dataSourceId": "9001", "metricCodes": ["M001", "M002"]},
     "citations": [{"chunkId": "7001"}]}
  ],
  "filters": [
    {"key": "f1", "componentType": "filter-bar", "elementId": "el_plan_f1",
     "props": {"fields": [
       {"name": "month", "type": "monthRange", "default": "last_12_months"},
       {"name": "tradeType", "type": "select", "dictType": "tradeType"},
       {"name": "region", "type": "select", "dictType": "region"}
     ]}}
  ],
  "resources": {
    "dataSourceIds": ["9001", "9002", "9003"],
    "dictTypes": ["tradeType", "region"],
    "metricIds": ["M001", "M002", "M003", "M004"]
  },
  "risks": [
    "M003 签约率依赖 ds_plan_monthly 的 signRate 字段，需确认三方接口是否直接返回",
    "ds_execution 仅在 prod 环境配置了凭据"
  ],
  "openQuestions": [
    "是否需要按发电类型（火电/风电/光伏）下钻？",
    "M005 偏差电量是否需要在首屏展示？"
  ]
}
```

---

## 5. Plan 确定性校验（约 0.2s）

```json
{
  "ok": true,
  "warnings": [
    {"code": "W_FIELD_UNVERIFIED", "section": "s3",
     "message": "signRate 在 ds_plan_monthly.result 中未声明，静态校验无法确认"},
    {"code": "W_ENV_MISMATCH", "section": "s4",
     "message": "ds_execution 仅在 prod 配置数据源"}
  ]
}
```

---

## 6. 用户确认（人机协同点）

用户做了三处修改：

1. **新增**「偏差电量」卡片 → 插入 `s8` / `el_plan_s8`，`componentType=metric-card`，数据源 9003，`user_added=true`；
2. **删除**「交易品种结构」饼图（觉得没必要）；
3. 明细表增加 `deviationQty` 列。

Plan 变为 v2，状态 `confirmed`，写 `rq_plan` + Mongo `ai_gen_plans`。

---

## 7. LLM #2 生成 PageSchema（SSE，约 78s）

事件序列：

```text
meta → reasoning* → delta*(约 56KB) → done
```

`done.result.schema`（截选）：

```json
{
  "pageName": "电力交易中长期分析",
  "moduleId": "101",
  "config": {"layout": "grid", "cols": 12, "theme": "default"},
  "elements": [
    {"id": "el_root", "type": "page", "children":
      ["el_filter", "el_s1", "el_s2", "el_s3", "el_s4", "el_s5", "el_s8", "el_table"]},
    {"id": "el_filter", "type": "filter-bar", "parentId": "el_root",
     "props": {"fields": [
       {"name": "month", "type": "monthRange"},
       {"name": "tradeType", "type": "select", "dictType": "tradeType"},
       {"name": "region", "type": "select", "dictType": "region"}
     ]}}
  ],
  "elementsMap": {
    "el_s5": {
      "id": "el_s5", "type": "line-chart", "parentId": "el_root",
      "props": {"xField": "month", "yField": "contractQty",
                "series": "tradeType", "smooth": true},
      "api": "contractMonthly"
    },
    "el_table": {
      "id": "el_table", "type": "data-table", "parentId": "el_root",
      "props": {"columns": [
        {"title": "月份", "field": "month"},
        {"title": "交易品种", "field": "tradeType", "dictType": "tradeType"},
        {"title": "合约电量", "field": "contractQty", "unit": "MWh"},
        {"title": "成交均价", "field": "avgPrice", "unit": "元/MWh"},
        {"title": "签约率", "field": "signRate", "unit": "%"},
        {"title": "履约率", "field": "fulfilRate", "unit": "%"},
        {"title": "偏差电量", "field": "deviationQty", "unit": "MWh"}
      ]},
      "api": "contractMonthly"
    }
  },
  "apis": {
    "contractMonthly": {"dataSourceId": "9001", "dataSourceCode": "ds_contract_monthly",
      "params": {"startMonth": "${month.start}", "endMonth": "${month.end}",
                 "tradeType": "${tradeType}", "region": "${region}"}},
    "planMonthly": {"dataSourceId": "9002", "dataSourceCode": "ds_plan_monthly"},
    "execution": {"dataSourceId": "9003", "dataSourceCode": "ds_execution"}
  },
  "dicts": {"tradeType": {}, "region": {}},
  "variables": {"month": {"type": "monthRange", "default": "last_12_months"}},
  "events": {}
}
```

---

## 8. 确定性校验 → 修复（约 0.4s + 31s）

第一轮报告：

```json
{
  "ok": false,
  "errors": [
    {"code": "E_FIELD_NOT_FOUND", "path": "elementsMap.el_table.props.columns[5].field",
     "message": "fulfilRate 不在 ds_contract_monthly.result 中，应为 fulfillRate"}
  ],
  "warnings": [
    {"code": "W_CALC_REMOTE", "path": "elementsMap.el_s3",
     "message": "signRate 依赖三方返回；若三方不返回，需要平台计算（当前 calc_mode=remote）"}
  ]
}
```

修复轮只回喂「校验报告 + 当前 schema + 确认版 Plan」，要求返回 JSON Patch：

```json
[
  {"op": "replace", "path": "/elementsMap/el_table/props/columns/5/field",
   "value": "fulfillRate"}
]
```

应用后第二轮校验 `ok=true`，保留 1 条 warning。SSE `done`：

```json
{
  "truncated": false,
  "validation": {"validated": true, "errors": 0, "warnings": 1, "repairRounds": 1},
  "citations": [
    {"chunkId": "7001", "documentId": "501", "heading": "2. 指标定义"}
  ]
}
```

---

## 9. 前端渲染

用户点预览，前端调现有 `GET /api/pages/published?env=dev`（草稿预览）或保存后走发布快照，拿到：

```json
{
  "page": { "elements": [], "elementsMap": {}, "apis": {}, "dicts": {}, "variables": {} },
  "module": {"id": "101", "styleSetIds": ["301"]},
  "styleSets": [],
  "dicts": [{"dictType": "tradeType", "items": []}, {"dictType": "region", "items": []}],
  "variables": [{"code": "month", "value": "..."}],
  "dataSources": [
    {"id": "9001", "code": "ds_contract_monthly", "url": "/api/trade/contracts/monthly"},
    {"id": "9002", "code": "ds_plan_monthly", "url": "/api/trade/plan/monthly"},
    {"id": "9003", "code": "ds_execution", "url": "/api/trade/execution"}
  ]
}
```

浏览器按 `apis` 映射请求三个三方接口，渲染 5 个 section + 筛选器 + 明细表。

---

## 10. 保存与回流

用户保存 → `POST /api/pages/update` → 发布 → 回调 free-knowledge 重建页面索引：

```json
{
  "pageId": "1201",
  "pageName": "电力交易中长期分析",
  "moduleId": "101",
  "summary": "按月展示中长期合约电量、成交均价、签约率、履约率与偏差电量，支持品种/地区筛选",
  "elementTypes": ["filter-bar", "metric-card", "line-chart", "data-table"],
  "apiCodes": ["ds_contract_monthly", "ds_plan_monthly", "ds_execution"],
  "dictTypes": ["tradeType", "region"],
  "componentCount": 9
}
```

下次有人说「做个和电力交易中长期分析类似的页面」，检索能直接召回它。

---

## 本次耗时

| 阶段 | 耗时 |
| --- | --- |
| 意图解析 + 检索 | 2.1s |
| LLM Plan | 22s |
| Plan 校验 | 0.2s |
| 用户确认 | 不计 |
| LLM 生成 | 78s |
| 校验 + 修复 | 31s |
| **合计** | **约 133s**（P95 目标 150s 内） |

---

## 这个模拟暴露的边界

1. **组件契约是硬前提**：`metric-card` 的 `props.metricCode/unit`、`line-chart` 的 `xField/yField` 必须和渲染器一致，否则生成出来渲染不了。
2. **`calc_mode` 必须提前定**：M003 签约率如果三方只返回 `signedQty/planQty`，当前设计不会算——Plan 会标风险，但不会自动补计算逻辑。后期指标 / 公式服务接入时通过 `MetricValueProvider` 扩展，不需要改 PagePlan 或 PageSchema。
3. **三方凭据不能随公开页面下发**：`ds_execution` 如果带 API Key，匿名访问会泄露；需要后端代取或签名短票。
4. **用户新增 section 要有标记**：`user_added=true`，否则校验器会把它当成「Plan 外的非法 section」。
5. **明细表跨数据源**：模拟里明细表只绑了 `contractMonthly`，`signRate/fulfillRate/deviationQty` 实际来自另外两个接口；真实实现要么由三方汇总接口一次返回，要么表格支持多数据源 join——这是当前 PageSchema 需要明确的点。
