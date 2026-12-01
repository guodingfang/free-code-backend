# 前端对接：生成质量（items 版）

> 适用版本：`fbd7ddf` 之后。访问入口 `http://192.168.9.123:9539/admin/ai-quality`。
> 本文替代《前端对接-生成质量自成长.md》，后者描述的 `/lessons/*` 与 `/variant/*` 已删除。

---

## 0. 一句话

**四个模块，所有"能改生成行为的东西"只有一个来源：`/api/ai/quality/items`。**

| 模块 | 回答的问题 | 数据来源 |
|---|---|---|
| 总览 | 整体质量怎么样、在变好还是变差 | `/quality/summary` `/quality/trend` `/quality/growth` |
| 质量 | 真实使用中的问题 | 同总览；问题**汇入**自成长 |
| 评测 | 跑题的结果 | `/eval/*`；失败断言**汇入**自成长 |
| 自成长 | 我采纳了什么、它在不在生效 | `/quality/items`（**唯一**） |

「汇入」不是复制数据，而是挖掘器把这两处的失败聚成 `items` 里的一条。

---

## 1. 三个枚举，先记住

### 1.1 `status`（严格三态）

| 值 | 含义 | 会注入吗 |
|---|---|---|
| `pending` | 待处理。可能是自动挖的候选，也可能是"待办"（还没有正文） | ❌ |
| `active` | 生效中 | ✅ |
| `retired` | 已停用。**不可复活** | ❌ |

> 没有 `testing`。A/B 双跑已移除（判不出来：11 条题时 1 条 = 9pt，同题三轮会
> 4/11、9/11、7/11 波动）。变体的"验证"就是人看。

### 1.2 `source`（谁创建的）

| 值 | 来源 | 能否自动启用 | 能否自动退役 |
|---|---|---|---|
| `auto-metric` | 线上失败签名挖的 | ✅ 证据够才启用 | ✅ 变差会 |
| `auto-eval` | 评测失败断言挖的 | ❌ 一律 pending | ❌ |
| `auto-suggestion` | 从改进建议采纳转来的 | 采纳即生效 | ❌ |
| `manual` | 人写的 | 直接生效 | ❌ |

**页面必须区分**：`manual` 的项永不被机器改动，自动项会被下一次挖掘刷新正文。

### 1.3 `type`（怎么注入）

| 值 | 长度上限 | 注入层 | 说明 |
|---|---|---|---|
| `RULE` | 120 字 | 按 `layers` | 单句约束，以「- 」开头逐条列出 |
| `VARIANT` | 2000 字 | `plan` + `act`（**不进 reason**） | 人写的整段指令，单独一段 |
| `EXEMPLAR` | — | 仅 `act` | **不落库**：范例由知识域实时检索，这里只是枚举值 |

### 1.4 `layers`（投递到哪个 prompt）

| 值 | 位置 | 说明 |
|---|---|---|
| `plan` | 规划（page_plan） | 组件组合在这一步定死，所以需求类必须进 |
| `act` | 生成 / 修改 / 修复 | 写 props、绑数据 |
| `reason` | Agent 的 ReAct 决策 | 只放"选哪个动作"类约束，**决策只有 256 token 输出预算** |

---

## 2. 接口清单

### 2.1 列表

```
GET /api/ai/quality/items?status=&type=&source=
→ { total, list: [Item] }
```

三个参数都可省略（同时给 `type` 与 `source` 时**以 type 优先**）。

### 2.2 统计

```
GET /api/ai/quality/items/stats
→ {
    counts:       { pending, active, retired },
    activeBySource: { "auto-metric": n, "auto-eval": n, "auto-suggestion": n, "manual": n },
    verdicts:     { pending, effective, no_effect, worse, unmeasurable, unknown },
    enabled:      true   // 总开关；false 时页头要提示"注入已全局关闭"
  }
```

### 2.3 详情

```
GET /api/ai/quality/items/{id}
→ Item    // 不存在返回 1100
```

### 2.4 手动新增

```
POST /api/ai/quality/items
{
  "type": "RULE" | "VARIANT",       // 默认 RULE
  "title": "可选，缺省取正文前 40 字",
  "text": "必填，见长度上限",
  "layers": ["act"],                 // 可选；RULE 默认 [act]，VARIANT 默认 [plan, act]
  "appliesTo": ["page_generate"],    // 可选；按 layers 推导
  "whenKeywords": ["分页"],          // 可选；非空时必须命中其一才注入
  "component": "ChartPro",           // 可选；页面里没有这个组件就不注入
  "targetCodes": ["PROP_TYPE"],      // 可选；用于效果度量
  "note": "为什么加这条"
}
→ Item（status 已经是 active）
```

**手动项直接生效**，没有"待处理"这一步。想先存草稿请改用 `pending` 的自动项，或建完立刻 `retire`。

### 2.5 编辑

```
PUT /api/ai/quality/items/{id}
{ "text": "...", "layers": [...], ... }
→ Item（version +1）
```

**只有两种情况可编辑**：
- `source=manual` 的项；
- 任意 `pending` 的项。

其它返回 `1200`「自动项的正文由挖掘器维护」。页面应在这些行上直接禁用编辑按钮。

### 2.6 裁决

```
POST /api/ai/quality/items/{id}/decide
{ "action": "activate" | "retire" | "ignore", "text": "可选", "reason": "可选" }
→ { id, status, text }
```

| action | 适用状态 | 约束 |
|---|---|---|
| `activate` | `pending` / `active` | **正文不能为空**。正文为空时把 `text` 一起传进来 —— 这是"建议 → 可注入"的正常路径 |
| `retire` | `pending` / `active` | 记 `retiredReason` |
| `ignore` | 仅 `pending` | 等同丢弃，`retiredReason=ignored` |

错误码：
- `1001` 参数/正文问题（正文为空、不可读、超长）；
- `1200` 状态不允许（已停用的不能直接启用、只有 pending 能 ignore）。

**`activate` 前必看**：如果 `pending` 项的 `text` 为空，页面必须弹输入框让人补一句。
否则点下去只会得到 1001。

### 2.7 批量裁决

```
POST /api/ai/quality/items/decide-batch
{ "ids": ["a","b","c"], "action": "retire" }
→ { total, succeeded, failed, results: [{id, ok, status|message}] }
```

**不整体回滚**：逐条返回。页面要展示"3 条成功、2 条失败"，而不是一句"操作失败"。

### 2.8 预览（最重要的一个）

```
POST /api/ai/quality/items/preview
{ "layer": "act"|"plan"|"reason", "scene": "page_generate_from_plan", "message": "做个明细页", "pageSchema": null }
→ {
    layer, scene, maxLessons,
    count,          // 会注入几条
    chars,          // 总字符数
    lessons: [ { id, type, kind, source, text, targetCodes, injectionCount } ],
    conflicts: [ { aId, bId, reason } ]
  }
```

**预览不写库、不计数。** 它是唯一能回答"我刚采纳的那条，下次生成真的会进去吗"的手段。

`conflicts` 非空时页面要提示"这两条可能互相矛盾，请人工确认"——**但不要自动阻止**：
误报一定存在，自动阻止会让人学会关掉这个功能。

### 2.9 立即挖掘 / 立即回写

```
POST /api/ai/quality/items/refresh   { "days": 7 }   → { windowDays, created, refreshed, skipped, candidates }
POST /api/ai/quality/items/effects                    → { checked, effective, noEffect, worse, pending, retired }
```

两个都是幂等/可重跑的。`refresh` 不重置人工裁决。

### 2.10 某层生效项（供 Agent 用）

```
GET /api/ai/quality/items/active?layer=reason
→ { items: [{ id, text }] }
```

**不需要 `ai:eval:manage`**：这些内容本身就是「平台已知缺陷」，对编辑者可见是刻意的。
前端一般不需要调它（Python Agent 调）。

---

## 3. Item 字段

```jsonc
{
  "id": "6b0e3764d4a630f3bcfae2cc",
  "dedupKey": "item:metric:UNKNOWN_PROP|ChartPro|config.props.legendPosition",
  "type": "RULE",              // RULE / VARIANT
  "kind": "UNKNOWN_PROP",      // PROP_TYPE / UNKNOWN_PROP / UNKNOWN_DICT / CHILD_TYPE
                               // DATA_BINDING / REQUIREMENT / EVAL_CHECK / ACTION
  "source": "auto-metric",
  "status": "active",
  "title": "ChartPro 没有 legendPosition 这个属性，不要写…",
  "text": "ChartPro 没有 legendPosition 这个属性，不要写；需要同类效果请用组件契约里已声明的属性。",
  "note": "为什么加这条（给人看，不注入）",

  "layers": ["act"],
  "appliesTo": ["page_generate", "page_modify", "page_generate_from_plan", "page_repair"],
  "whenKeywords": [],
  "component": "ChartPro",
  "propPath": "config.props.legendPosition",

  "evidence": { "count": 3, "days": 2, "firstSeen": "2026-11-30", "lastSeen": "2026-12-01", "samples": [...] },
  "evidenceCount": 3,
  "evidenceDays": 2,

  "targetCodes": ["UNKNOWN_PROP"],
  "targetDimension": null,
  "effectNote": null,           // 不可度量时这里有一句话，页面直接显示

  "injectionCount": 2,          // **累计**注入次数，单调递增
  "lastInjectedAt": "2026-12-01 11:18:27",

  "baselineRate": 0.6,
  "effectRate": 0.1,
  "effectSamples": 40,          // 窗口内注入样本数（与 injectionCount 语义不同）
  "effectDelta": -0.5,          // effectRate - baselineRate；负 = 变好

  "verdict": "effective",       // pending / effective / no_effect / worse / unmeasurable / unknown
  "verdictAt": "2026-12-01 10:00:00",
  "effectiveStreak": 1,         // 连续 effective 次数（强化门槛）

  "decidedBy": "admin",
  "createdAt": "...", "activatedAt": "...", "retiredAt": null, "retiredReason": null,
  "version": 2
}
```

### 3.1 必须按这三个规则渲染的字段

#### `effectDelta` 的符号

```
effectRate - baselineRate
  负 → 目标错误率下降 → **变好**
  正 → 变差
```

与"越大越好"的直觉相反。列表里建议直接显示 `-50.0pt` 并配绿色向上箭头，
**不要**写成"改善 -50%"。

#### `verdict = unmeasurable`

这**不是**"还没观察够"，是"永远等不到结论"（需求类断言在线上没有对应错误码）。

页面文案必须是「不可度量」+ 显示 `effectNote`，**不能**显示成"观察中"或"暂无数据"——
那会让人一直等一个不会来的结果。

#### `injectionCount` vs `effectSamples`

| 字段 | 语义 | 何时增长 |
|---|---|---|
| `injectionCount` | **累计**注入次数 | 每次生成注入它 +1 |
| `effectSamples` | **当前回写窗口内**的样本数 | 每次效果回写重算 |

一个 500 次注入的项，`effectSamples` 可能只有 40。两者不能相加、不能互相当作对方的解释。

---

## 4. 四个模块怎么排

### 4.1 总览

三个接口，都在 `ai/eval/growth` 与 `ai/quality` 下：

```
GET /api/ai/eval/growth/summary?days=7&includeEval=false
GET /api/ai/eval/growth/trend?days=30&includeEval=false
GET /api/ai/quality/summary            （含线上 + 评测两段）
```

#### 指标改名（3 处，只改文案，接口字段名不动）

| 接口字段 | 旧文案 | 新文案 | 为什么 |
|---|---|---|---|
| `structureRate` | 结构合法率 | **零校验错误率** | 它只算 `errorCount`，不算 warnings。原名让人以为 warning 也算 |
| 评测段的结构合法率 | 结构合法率 | **评测结构通过率** | 与上面是两个不同分母，用同一个名字必然被混读 |
| `coverage` | 覆盖率（KPI 位） | 降权为次要指标 | 它只说明"有没有上报"，不说明质量 |

#### ⚠️ 必须新增一格：警示率 `warningRate`

`growth/summary` 与 `growth/trend` **都已有这个字段**（本次新增），但线上看板还没用它。

| 字段 | 定义 | 实测值（30 天） |
|---|---|---|
| `structureRate` | 成功样本中 `errorCount == 0` 的占比 | 96.6% |
| `warningRate` | 成功样本中 `warningCount > 0` 的占比 | **35.5%** |
| `avgWarnings` | 成功样本的平均警告条数 | 1.20 |

**为什么必须两个都显示**：`PROP_TYPE` 与 `UNKNOWN_PROP` **都是 warning，不是 error**。
所以原来只看"零校验错误率"时，规则库正在针对的那类问题**在 KPI 里完全没有被计数** ——
96.6% 看起来很好，而 35.5% 的样本其实带着契约类警告。两个数回答的是不同问题：

```
structureRate   = 页面能不能编译通过
warningRate     = 有多少条页面在用「契约里不存在的属性」勉强跑着
avgWarnings     = 平均每条有几个（会被"少数样本一堆警告"拉高，不如 warningRate 稳）
```

#### 趋势图的两个口径

| 情况 | 接口怎么给 | 前端必须怎么做 |
|---|---|---|
| 那天没有任何生成 | 该日期**不出现在 `points` 里** | 折线断开 + 日期标灰，**不要补 0** |
| 那天有生成但 `successCount=0` | 比率字段为 `null` | 同上，断开 |

实测：14 天窗口只有 9 个点（11-28/29 无流量），接口没有造假点。
若前端自己按 `days` 补齐日期数组，必须把缺失日标成"无数据"而不是 0 ——
填 0 会让"埋点没接上"看起来像"质量崩了"。

#### 其它已有字段（不需要改，列出来避免误删）

| 字段 | 含义 |
|---|---|
| `sampleCount` / `successCount` / `failureCount` | 尝试数 / 成功数 / 失败数。分母是**尝试数** |
| `successRate` | 成功 / 尝试。用户体感最直接的一个 |
| `errorFreeRate` | 与 `structureRate` **同值**（语义化别名，为兼容保留） |
| `firstPassRate` | 一次过（无修复轮次）占比 |
| `propTypeRate` | 带 `PROP_TYPE` 的样本占比 |
| `avgRepairRounds` | 平均修复轮次 |
| `attribution` | 失败归因桶（结构/契约/需求/资源/超时/随机） |
| `adoption` | 采用率（分母是 `reported`，不是全部生成） |
| `knowledge` | 知识传导链（变体/规则/范例的命中与提升） |
| `topIssuePaths` | 最高频的属性错误路径 Top10 |
| `fingerprintHash`（**每个 point**） | 当天的主指纹（众数）。相邻点相同才算是同一段 |
| `mixedCondition`（**每个 point**） | 当天内部出现了多个指纹（典型是一天里混着多个场景） |
| `fingerprintChanged`（顶层） | **跨天**主指纹变过 → 前后不可比。口径 12-01 变更：以前按"每一行"比，几乎永远为 true |
| `mixedCondition`（顶层） | 窗口内存在混合了多个指纹的日期。与 `fingerprintChanged` 是两个信号 |

> ⚠️ `fingerprintChanged` 的口径 2026-12-01 改过：从"窗口内出现过几个不同指纹（按行）"
> 改成"每天的主指纹有几个不同"。按行比时一天里就有 9 个不同指纹，这句话天天出现，
> 人就会学会忽略它。
>
> 另外：**趋势图的 tooltip 出现多组重复行**是前端已知问题，补丁见
> `docs/frontend-patches/GrowthTrendPanel-tooltip-dedupe.md`。

`quality/summary` 的评测段另有：`usableRate` / `requirementRate` / `requirementTotal` /
`coverage` / `regressed` / `fixed` / `crossMetricVersion`。其中：

- `requirementRate`（需求符合率）是唯一回答"准不准"的数字。
  实测反例：`P2-G01` 丢了 10 条预期断言，`usableRate` 仍然 100%；
- `crossMetricVersion=true` 时**比率不可比**，前端必须断线，不能画成"下跌"。

#### 评测结果里新增了 `cap:*` 检查项（12-01）

用例的 `expect.capabilities`（`filter` / `kpi` / `trend` / `table` / `pagination` / `tabs` /
`ranking` / `minimal` …）**以前一条 check 都不产生**，现在会出现在 `checks` 里：

```jsonc
{ "name": "cap:filter", "ok": false, "severity": "soft",
  "detail": "0/1 通过；首个失败：出现 0 / 需要 1 种（SearchForm|FilterForm）" }
```

| 前端要知道的 | 说明 |
|---|---|
| **不影响任何既有指标** | `cap:*` 是 soft，不在 `usableChecks`；也**不计入 `requirementRate`** |
| **一个标签只有一条** | 即使规则里配了 3 个 check，也只出 `cap:<label>` 一条，`detail` 里写 `2/3 通过` |
| 失败时会同时进 `observations` 和 `failed` | 与其它 soft 检查项一致（如 `type:X`），这不是新行为 |
| 可能出现 `capabilities`（无冒号） | 表示**能力规则整体读不到**，是评测环境问题，不是页面问题 |
| `detail` 里说"未配置 / 不代表页面不合格" | 说明该标签在规则库里不存在（拼写不一致或未配置）——**别渲染成质量下降** |

**建议展示方式**：评测结果详情里单独一行「能力断言」，按标签显示 `✔ filter` / `✘ trend`，
hover 出 `detail`。不要把它混进"失败用例"列表 —— 它是 soft 的，用例可能仍然 `usable=true`。

### 4.2 质量

与总览同源，只是下钻。本页不需要新接口。

问题清单底部加一个「汇入自成长」按钮 → 调 `POST /items/refresh`。

### 4.3 评测

复用 `/eval/*`。**删掉这两块**：

- 「发起 A/B」（接口已不存在）
- 「变体列表」入口（变体现在是 `items?type=VARIANT`）

### 4.4 自成长（重写）

三段式。

#### 第 1 段：问题（pending）

```
GET /items?status=pending
```

每行显示：
- `source` 徽标（自动挖 / 评测 / 人工）
- 正文（`text`）；**为空时整行标黄，按钮文案改成「补一句并启用」**
- 证据：`evidenceCount` 次 / `evidenceDays` 天，展开看 `evidence.samples`
- 按钮：`启用` `忽略`

「补一句并启用」→ 弹输入框 → `POST /{id}/decide {action:"activate", text:"..."}`。

#### 第 2 段：生效（active）

```
GET /items?status=active
```

每行显示：
- 正文
- `layers` 徽标（plan / act / reason）
- `injectionCount` 「已注入 N 次」
- `verdict` 徽标：
  - `effective` 绿「有效 Δ-xx pt」
  - `no_effect` 灰「无明显差异」
  - `worse` 橙「更差」（自动项此时已被自动停用，见下面说明）
  - `unmeasurable` 灰「不可度量」+ `effectNote`
  - `pending` 蓝「观察中（N/30 样本）」
- 按钮：`停用`（`/decide {action:"retire"}`）、`预览`（打开预览抽屉）

**预览抽屉**是这一页的核心交互：

```
点「预览」→ POST /items/preview {layer:"act", message: <用户输入的一句需求>}
          → 展示"这次会注入的 N 条 + 总字符数 + 冲突提示"
```

#### 第 3 段：已停用（retired）

```
GET /items?status=retired
```

只读。显示 `retiredReason`：

| reason | 文案 |
|---|---|
| `manual` | 人工停用 |
| `ignored` | 已忽略 |
| `effect-regression` | **效果回退，系统自动停用** |
| `graduated` | 已固化进系统提示（强化机制，本期未启用） |
| `rejected-on-propose` | 提出时即被拒 |

「已停用」的项**没有恢复按钮**（状态机不允许）。要恢复请新建一条 —— 这是刻意的：
留下"为什么停用"的记录比省一次点击重要。

---

## 5. 必须删掉的旧东西

| 文件 / 组件 | 原因 |
|---|---|
| `ComponentKnowledgeTab` | 组件知识已在 `/admin/knowledge/components`，重复 |
| 「发起 A/B」按钮与相关弹窗 | `/eval/runs/start` 不再接受 `mode=ab` |
| 「变体」独立页签 | 改成 `items?type=VARIANT` |
| 对 `/quality/lessons/*` 的所有调用 | 接口已删，会 404 |
| 对 `/eval/variant/*` 的所有调用 | 接口已删，会 404 |

---

## 6. 页面文案的三条红线

| 不要说 | 要说 | 为什么 |
|---|---|---|
| 「已验证有效」 | 「注入组比对照组低 X pt」 | 这是**相关性**不是因果。A/B 已移除，没有因果证据 |
| 「自动学习」 | 「自动挖掘」 | 它不会自己变聪明，只是把重复出现的错误写成约束 |
| 「AI 优化了提示词」 | 「系统提示未改动」 | 注入只追加在用户消息末尾，`system.md` 是版本化静态文件 |

---

## 7. 联调自查

| # | 检查 | 命令 |
|---|---|---|
| 1 | 列表能出 7 条 | `GET /items` |
| 2 | 预览 act 返回 3 条 | `POST /items/preview {"layer":"act","message":"做一个持仓明细页面"}` |
| 3 | 预览 plan 只返回 VARIANT | 同上，`layer:"plan"` |
| 4 | 预览 reason 返回 0 条 | 同上，`layer:"reason","scene":"agent"` |
| 5 | 空正文 pending 项点启用被拒 | `POST /items/{id}/decide {"action":"activate"}` → 1001 |
| 6 | 已停用项点启用被拒 | → 1200 |
| 7 | 自动生效项不可编辑 | `PUT /items/{id}` → 1200 |
| 8 | 手动新增后立刻 active | `POST /items` → `status=active` |
| 9 | 注入次数会涨 | 跑一次生成后 `injectionCount +1` |
| 10 | 详情不存在 | `GET /items/nosuchid` → 1100 |
| 11 | 警示率有值 | `GET /eval/growth/summary?days=30&includeEval=true` → `warningRate` 非 null |

**第 5 条有个前提**：库里得先有一条 `text` 为空的 `pending` 项。
当前 7 条数据里没有这种（唯一的空正文来源是「从改进建议采纳」，
迁移时按设计没有把建议灌进 items）。要验证这条，先走一遍：

```
POST /items  或  从建议队列采纳一条（不带 text）
→ 该 item 会是 pending 且 text 为空
→ 再点启用，应得 1001
```

这条校验本身有单测覆盖（`ItemServiceTest.activateRequiresText`），
联调时如果造不出数据，可以跳过，不必为了它去改库。
