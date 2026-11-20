# 前端对接：AI 自成长看板（P1）

> 面向前端。本文只讲**这一期需要前端做的**，接口全部已上线，可直接联调。
> 交付日期：2026-11-20　｜　后端状态：**P1 已完成并验证**
> 总方案见 `docs/Agent前端对接-完整版.md`（本文是自成长部分的施工版）。

---

## 0. 一句话总结

新增两个接口：**看生成质量是否在变好**。前端在 `/admin/ai-quality` 加一个「自成长」Tab。

```text
后端：GET /api/ai/eval/growth/summary + /trend（+ 复用 knowledge/components/knowledge/stats）
前端：4 张指标卡 + 1 张趋势折线（指纹变化处必须断线）
```

---

## 1. 为什么要有这个（背景）

现有 `/admin/ai-quality` 看的是**评测基线**（`drift/*`）——只在有人手动跑评测时才有数据，
一年也就几十条。

「自成长」看的是**每一次生成**：每天几十条，用来回答「整体在变好还是变坏」。

| | drift（已有） | growth（新增） |
|---|---|---|
| 数据来源 | 跑评测时产生 | 每次生成自动记一条 |
| 频率 | 一年几十条 | 一天几十条 |
| 回答 | 这版比上版好还是坏 | 整体趋势上行还是下行 |

---

## 2. 接口一：成长汇总

```http
GET /api/ai/eval/growth/summary?days=7
```

`days` 默认 7，范围 1–180。

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "windowDays": 7,
    "sampleCount": 1,
    "since": "2026-11-13 17:36:02",
    "errorFreeRate": 1.0,
    "avgWarnings": 0.0,
    "propTypeRate": 0.0,
    "avgRepairRounds": 0.0,
    "fingerprint": "645e3271",
    "fingerprintChanged": false
  }
}
```

| 字段 | 含义 | 前端怎么用 |
|---|---|---|
| `sampleCount` | 窗口内的生成次数 | 为 0 时显示空态，不画图 |
| `errorFreeRate` | 零校验错误的比例（0–1） | 指标卡，**越高越好** |
| `avgWarnings` | 平均警告数 | 指标卡，**越低越好** |
| `propTypeRate` | 出现「属性类型错误」的比例 | 指标卡，**越低越好**（当前最大劣化来源） |
| `avgRepairRounds` | 平均自动修复轮数 | 指标卡，越低说明一次成型率越高 |
| `fingerprint` | 当前环境指纹 | 用于显示「当前：模型 X / prompt 版本 Y」 |
| `fingerprintChanged` | 窗口内是否换过环境 | `true` 时在图上加提示 |

⚠️ **无数据时字段是 `null`，不是 0，也不是错误**（`code` 仍是 0）：

```json
{ "sampleCount": 0, "errorFreeRate": null, "avgWarnings": null, ... }
```

前端要判断 `sampleCount === 0` 显示空态，**不要把 null 当 0 画**（那会画出一条「完美」的假曲线）。

---

## 3. 接口二：成长趋势

```http
GET /api/ai/eval/growth/trend?days=30
```

```json
{
  "code": 0,
  "data": {
    "windowDays": 30,
    "sampleCount": 1,
    "fingerprintChanged": false,
    "points": [
      {
        "date": "2026-11-20",
        "sampleCount": 1,
        "errorFreeRate": 1.0,
        "avgWarnings": 0.0,
        "propTypeRate": 0.0,
        "fingerprintHash": "645e3271"
      }
    ]
  }
}
```

`points` **已按日期正序**，可直接画折线。

### ⚠️ 最重要的一条：指纹变化必须断线

```text
fingerprintHash 变化 = 换了模型 / 改了 prompt / 换了场景
此时前后两天的指标不可直接比较
必须断开折线，并在断点标注变化原因
```

不这么做的后果：换了个更强的模型，曲线会显示成「平稳上升」，
而实际上跨过了两个不可比的环境 —— 趋势是假的，据此做的决策也是错的。

```ts
// 断线实现思路：把 points 按 fingerprintHash 分组成多段
function segmentByFingerprint(points: Point[]): Point[][] {
  const segments: Point[][] = [];
  let current: Point[] = [];
  let lastHash: string | null = null;
  for (const p of points) {
    if (lastHash !== null && p.fingerprintHash !== lastHash) {
      segments.push(current);
      current = [];
    }
    current.push(p);
    lastHash = p.fingerprintHash;
  }
  if (current.length) segments.push(current);
  return segments;
}
// 每个 segment 画一条独立折线，段与段之间留空
```

---

## 4. 接口三：组件知识（复用已有，新增一个端点）

```http
GET /api/knowledge/components/knowledge/stats
```

```json
{
  "code": 0,
  "data": {
    "componentCount": "55",
    "avgConfidence": 0.3,
    "withUseWhenCount": "0",
    "withSemanticDescCount": "0",
    "useWhenCoverage": 0.0
  }
}
```

| 字段 | 含义 |
|---|---|
| `componentCount` | 组件总数 |
| `avgConfidence` | 平均置信度（派生契约默认 0.3，随观测样本积累上升） |
| `useWhenCoverage` | 有「什么时候用我」说明的组件占比 |

⚠️ **`componentCount` / `withUseWhenCount` 是字符串**（项目全局把 `Long` 序列化成字符串，
防雪花 id 精度丢失）。要算数请先 `Number()`。

```ts
const count = Number(data.componentCount ?? 0);
```

⚠️ **`avgConfidence` 长期停在 0.3 说明知识自生长还没生效** ——
这不是组件少，是「观测数据还没积累」。前端不用做特殊处理，但看板上值得加一行提示。

---

## 5. 页面结构建议

```text
/admin/ai-quality
├── Tab「评测基线」（已有，保持不动）
└── Tab「自成长」（新增）
    ├── 时间窗切换：7 天 / 30 天 / 90 天
    ├── 4 张指标卡
    │    零错率 100%      平均警告 0.0
    │    类型问题 0%      平均自修 0.0 轮
    ├── 趋势折线（可切换指标）
    │    ⚠️ 指纹变化处断开 + 标注
    └── 组件知识小结
         组件 55 个 · 平均置信度 0.30 · useWhen 覆盖 0%
```

### 空态文案

```text
标题：还没有生成记录
说明：这个是「每次生成」的观测指标，产生一次生成后就会出现数据
（不是配置问题，不需要找人处理）
```

对 `sampleCount === 0`，**不要**显示「配置错误」或「请联系管理员」——那会误导。

---

## 6. 加载策略

```text
summary 与 trend 可以并行请求，互不依赖
组件知识单独请求；失败只隐藏那一块，不影响主图
建议：trend 用 30 天默认，指标卡跟着时间窗切换
刷新频率：手动刷新即可（这是趋势看板，不需要实时）
```

---

## 7. 错误处理

| 情况 | 前端行为 |
|---|---|
| `sampleCount = 0` | 显示空态，**不重试** |
| 字段为 `null` | 显示 `—`，不要显示 0 |
| 组件知识接口失败 | 隐藏该卡片，其余照常 |
| `code = 1003` | 提示重新登录（权限未同步） |
| `code = 1004` | 提示联系管理员（确实没权限），**不要**引导重登 |
| `code = 1100` | 不会出现（无按 id 查询） |

---

## 8. 不需要前端做的

```text
✗ 不需要上报任何数据 —— 埋点在后端生成完成时自动记录
✗ 不需要传 userId —— 网关注入
✗ 不需要手动触发 —— 每次生成自动累计
✗ 不需要心跳轮询 —— 趋势看板手动刷新即可
```

---

## 9. 联调自测清单

```text
[ ] 没有生成记录时：显示空态，不显示 0，不报错
[ ] 产生一次生成后：sampleCount 变 1，指标卡有值
[ ] 趋势图按日期正序，单点也能正常渲染
[ ] 指标卡与趋势图的时间窗切换联动正确
[ ] 组件知识卡片能显示 55 / 0.30 / 0%
[ ] componentCount 做了 Number() 转换（不是字符串直接参与运算）
[ ] 空态文案说的是「还没有生成记录」，不是「配置错误」
[ ] 1004 提示联系管理员，不引导重登
```

---

## 10. 后续会加什么（提前知道，不用现在做）

```text
P2  组件知识库页：每个组件的 prop 观测明细（声明类型 vs 实测类型）
P3  范例池页：从零错草稿里挑出的 few-shot 样本，可启停
P4  自修轨迹：修复了多少轮、修了什么
P5  变体管理：自动 A/B 产生的候选规则，可采纳/否决
```

这些都会挂到同一个 `/admin/ai-quality` 下，届时再给具体契约。

---

## 11. 这一期后端实际改了什么（便于理解指标含义）

```text
1. 参考页面选样：从「LIKE 匹配不到就取最近 3 个」改成
   走 ngram 全文索引 + 相关性门槛 + 通用词剔除
   实测：「营收分析页」→ 命中；「库存盘点」→ 空；「有哪些组件」→ 空
   （旧逻辑三种都会给你 3 个无关页面）

2. 每次生成记一条轻量观测（场景/错误数/警告码/自修轮数/耗时/指纹）
   —— 这就是 growth 接口的数据来源

3. 组件知识统计端点，供看板显示「知识积累程度」
```

**指标口径说明**：`errorFreeRate` 统计的是「校验零错误」的比例，
不代表页面渲染正确或业务语义正确 —— 这一点和已有 `validated` 的语义一致。
