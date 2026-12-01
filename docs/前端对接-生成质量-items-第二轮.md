# 前端调整清单（2026-12-01 第二轮）

> 基线：前端已完成 items 版自成长（台账 / 改进建议 / 范例池 三段、预览弹窗、指标卡）。
> 本轮后端做了 4 处语义变更 + 2 处数据变更，前端需要跟。
> 逐条给「现象 → 原因 → 改法 → 验收」，可以直接照着改。

---

## 0. 先把线上报错归位

我对着 `192.168.9.123:9539` + 本机后端逐个接口验证过，**当前 5 个请求在报错**：

| 请求 | 现在返回 | 原因 | 归谁改 |
|---|---|---|---|
| `GET /ai/quality/suggestions` | **1100** 接口不存在 | 后端已删（理由见 §1） | 前端 |
| `GET /ai/quality/suggestions/stats` | **1100** | 同上 | 前端 |
| `POST /ai/quality/suggestions/generate` | **1100** | 同上 | 前端 |
| `POST /ai/quality/suggestions/decide` | **1100** | 同上 | 前端 |
| `GET /knowledge/exemplars/*` | ~~失败~~ → **已修** | **knowledge 服务（8084）没启动**，不是代码问题。我已重启 | 已解决 |

其余 28 个请求全部 `code=0`（含 `preview` / `effects` / `capability-rules/dry-run` / `cases/detail` / `regression/cases`）。

> 补充：这次顺便修了一个后端缺陷 —— 接口不存在时原来返回 **5000「服务端未知异常」**，
> 前端会当成服务故障去重试/告警。现在返回 **1100「接口不存在或已下线：<路径>」**。
> 所以如果你看到 1100，先怀疑"这个接口被删了"，不要当服务挂了。

---

## 1. 删掉「改进建议」段（4 个接口已删除）

### 现象
自成长有三个段：台账 / 改进建议 / 范例池。点「改进建议」整块报错。

### 为什么删

实测这个队列在当前数据上**只产出过 1 条，而且那条是废的**：

```
30 天真实归因（439 个成功样本）
{"structure":15, "contract":0, "requirement":0, "resource":0, "timeout":0, "random":2}
```

- `CONTRACT_FIX` / `RESOURCE_SYNC` / `CONFIG_FIX` 三类 **30 天命中 0 次** —— 代码写了但从未触发；
- 唯一那条（`structure` 桶，11-24 创建，挂 7 天没人动）内容是
  「提出一条变体…**再跑 A/B**」——**A/B 已经删了，指引是错的**；
- 而且它只说"结构校验失败 11 次"，**说不出该改哪一句**。items 的挖掘器已经把同一批失败签名
  挖成了可直接注入的具体规则（"ChartPro 没有 legendPosition 这个属性，不要写…"）。

它的效果度量方法也站不住：采纳后对比**全量** `structureRate`，是用总体波动量单条改动。
items 是按 `targetCodes` 分注入组/基线组，粒度细得多。

### 改法

**`EvolveTab.tsx`**

```diff
 import { defineComponent, ref } from 'vue';
 import ExemplarTab from './ExemplarTab';
 import ItemsPanel from '../components/ItemsPanel';
 import Segment, { type SegmentItem } from '../components/Segment';
-import SuggestionQueue from '../components/SuggestionQueue';

 const SEGMENTS: SegmentItem[] = [
   { label: '台账', value: 'items' },
-  { label: '改进建议', value: 'suggestions' },
   { label: '范例池', value: 'exemplars' },
 ];
```

```diff
       <div class="flex h-full min-h-0 flex-col gap-2">
         {segment.value === 'items' ? (
           <ItemsPanel titleExtra={segmentSlot} />
-        ) : segment.value === 'suggestions' ? (
-          <SuggestionQueue titleExtra={segmentSlot} />
         ) : (
           <div class="flex min-h-0 flex-1 flex-col">
             <ExemplarTab titleExtra={segmentSlot} />
           </div>
         )}
       </div>
```

**`src/api/modules/aiQuality.ts`**：删掉
`generateSuggestionsApi` / `getSuggestionsApi` / `getSuggestionStatsApi` /
`decideSuggestionApi` / `writebackSuggestionsApi`。

`SuggestionQueue.tsx` 组件文件可一并删除。

### 验收
自成长只剩 **台账 / 范例池** 两段，控制台没有 1100。

---

## 2. 已停用项加「恢复」（**这条最重要**）

### 现象
已停用段没有任何入口，只能新建一条。

### 为什么改

"不可复活"是我一开始的设计，理由是"要留下为什么退役的记录"。这理由站不住：

1. **机器判错时人无法纠正**：`effect-regression` 是按 30 个样本的相关性自动停的，
   完全可能是噪声。人认为是误判却没有入口改回来 —— 违背"最终由人决定"；
2. **"重新挖取"根本不会复活**：`dedupKey` 是稳定的
   （`item:metric:PROP_TYPE|ChartPro|…`），挖掘器再次命中时只刷新证据、不动 `status`。
   所以原来那句"请重新挖取或新建一条"**对自动项是错的指引**；
   "新建一条"又会造出 dedupKey 不同、正文相同的重复项。

现在改成：**允许复活 + 重置观测窗口 + 写 `history`**。审计性靠记录保证，不靠禁功能保证。

**唯一仍禁止的是 `graduated`**（已固化进 `system.md`，复活会重复注入）。

### 新增字段（`Item`）

| 字段 | 类型 | 用途 |
|---|---|---|
| `canActivate` | boolean | **后端算好的**"这条现在能不能启用"。按钮 disabled 直接用这个 |
| `cannotActivateReason` | string \| null | 不能启用的原因文案，**直接显示，不要自己编** |
| `history` | `[{event, at, by, reason}]` | 最多 20 条。`event ∈ activated / retired / revived / ignored` |
| `revivedCount` | number | 复活次数 |
| `lastRevivedAt` / `lastRevivedBy` | | 最后一次复活的时间与人 |

`canActivate=false` 的三种原因：
- `已在生效中`
- `已固化进系统提示（graduated），启用会与 system.md 重复注入`
- `还没有可注入正文，请先补一句`

> 为什么由后端给：状态规则一旦有两份实现，迟早出现"按钮可点但接口报 1200"。

### 复活时后端会做什么（**前端要理解，否则会以为是 bug**）

```
status       retired → active
activatedAt  重置为 now
verdict      → pending
baselineRate / effectRate / effectSamples / effectiveStreak  → 清空 / 归零
injectionCount                                              → **不变**（累计值，不清零）
revivedCount +1，history 追加一条 revived
```

重置观测窗口是必须的：不重置的话，效果回写会拿"停用之前"的旧基线立刻再判一次，
一条刚被人纠正的项第二天又被机器停掉 —— 那不是纠正，是拉锯。

### 改法

**三处文案**（都在 `ItemsPanel.tsx` / `items.ts`）：

```diff
- * `retired` 不可复活，所以已停用段没有任何恢复或编辑入口。
+ * `retired` 可以恢复（唯一例外是 graduated：已固化进 system.md，恢复会重复注入）。
+ * 用后端给的 canActivate / cannotActivateReason 决定按钮，不要自己拼状态规则。
```

```diff
         const detail =
           action === 'retire'
-            ? '停用后不再注入；状态机不允许复活，要恢复请新建一条。'
+            ? '停用后不再注入；之后可以在「已停用」里恢复。'
             : '忽略等同丢弃（retiredReason=ignored），之后不会再出现在待处理里。';
```

```diff
-                      <span>已停用不可复活 —— 要恢复请新建一条。</span>
+                      <span>已停用可以恢复；恢复后重新开始观察（注入次数不清零）。</span>
```

**已停用段每行加按钮**：

```tsx
<Button
  disabled={!item.canActivate}
  title={item.cannotActivateReason ?? undefined}
  onClick={() => onDecide(item.id, 'activate')}
>
  恢复
</Button>
{item.revivedCount > 0 ? (
  <span class="text-[10.5px] text-foreground-disabled">
    已恢复 {item.revivedCount} 次
    {item.lastRevivedBy ? `，最近由 ${item.lastRevivedBy}` : ''}
  </span>
) : null}
```

**`items.ts` 的 `RETIRED_REASON_LABEL` 补一条**（`rejected-on-propose` 已有，`graduated` 文案要改）：

```diff
-  graduated: '已固化进系统提示（强化机制，本期未启用）',
+  graduated: '已固化进系统提示，不可恢复（恢复会与 system.md 重复注入）',
```

**生命周期时间线**（可选但很便宜，`history` 已有）：

```
激活(11-30 admin) → 停用(12-01 auto：效果回退) → 恢复(12-01 admin)
```

这是"这条为什么停过两次"的唯一答案。之前禁止复活就是为了保住这条信息，
现在信息由 `history` 承载，功能就不必被限制了。

### 验收
1. 已停用段每行有「恢复」；`graduated` 那条置灰 + tooltip；
2. 点恢复 → 该条跳到"生效"段，`verdict=pending`、`injectionCount` **没变**；
3. 详情里 `revivedCount=1`、`history` 有 `revived` 那条。

---

## 3. 类型不再让人选（**回答你问的"单句规则 vs 整段变体"**）

### 结论：这两个东西的区别被我设计错了

| 维度 | 单句规则 RULE | 整段变体 VARIANT |
|---|---|---|
| 段落标题 | `[本平台已知缺陷（必须避免…）]` | `[额外要求]` |
| 长度上限 | 120 字 → **现 200 字** | 2000 字 |
| 默认投递层 | `[act]` | `[plan, act]` |
| 段内预算 | 总预算 83% | 总预算 50% |
| 典型来源 | 机器挖的 | 人写的 |

**唯一真正重要的是第一行：段落标题。** 同一句话放错段落，模型读法完全不同 ——
`[已知缺陷]` 是"绕开坑"，`[额外要求]` 是"多做这件事"。

而"缺陷还是要求"跟**长度无关**。旧实现按 type 分段，看似等价（机器挖的都短、人写的都长），
但那是巧合：

> 一条 150 字的平台缺陷被长度上限逼成 VARIANT，就被挂上了 `[额外要求]` 标题。
> 模型会把"别碰这个坑"读成"多做这件事" —— 错误方向恰好是最糟的那个。

### 新规则

```
段落（注入时挂哪个标题）  ← 由 kind 决定
  kind ∈ PROP_TYPE / UNKNOWN_PROP / UNKNOWN_DICT / CHILD_TYPE
        / SCHEMA_SHAPE / ELEMENT_ID / DATA_BINDING   → 缺陷段
  其余                                             → 额外要求段

type（内部档位，不展示给人）  ← 由正文长度自动推导
  ≤200 字  → RULE
  >200 字  → VARIANT
  调用方传的 type 一律忽略
```

### 改法

#### 3.1 表单：把「类型」换成「这条在说什么」

```diff
-  const TYPE_OPTIONS: ItemType[] = ['RULE', 'VARIANT'];
+  // 语义由 kind 决定：缺陷约束（别碰）vs 额外要求（多做）。
+  // type 只影响长度上限与默认投递层，后端按长度自动推导，不该让人选。
+  const KIND_INTENT_OPTIONS = [
+    { value: 'REQUIREMENT', label: '额外要求（这次要多做什么）' },
+    { value: 'UNKNOWN_PROP', label: '平台缺陷（这些属性/组件不存在，别碰）' },
+    { value: 'DATA_BINDING', label: '平台缺陷（数据组件必须绑来源）' },
+    { value: 'CHILD_TYPE', label: '平台缺陷（父子结构要放对）' },
+  ] as const;
```

`blankItemForm` 的 `type` 字段删掉，换成 `kind`（默认 `REQUIREMENT`）。

提交时**不要再传 `type`**，改传 `kind`：

```ts
await createItemApi({
  kind: form.kind,          // ← 新增
  text: form.text.trim(),
  layers: form.layers,
  appliesTo: form.appliesTo,
  whenKeywords: form.whenKeywords,
  component: form.component || undefined,
  note: form.note || undefined,
});
```

#### 3.2 列表里的标签：显示语义，不显示档位

```diff
-              {ITEM_TYPE_LABEL[item.type]}
+              {ITEM_INTENT_LABEL[item.kind] ?? ITEM_KIND_LABEL[item.kind] ?? '额外要求'}
```

`items.ts` 加：

```ts
/** 列表主标签：这条在说什么。比"单句/整段"有用得多 —— 后者是长度，不是语义 */
export const ITEM_INTENT_LABEL: Record<string, string> = {
  PROP_TYPE: '平台缺陷',
  UNKNOWN_PROP: '平台缺陷',
  UNKNOWN_DICT: '平台缺陷',
  CHILD_TYPE: '平台缺陷',
  SCHEMA_SHAPE: '平台缺陷',
  ELEMENT_ID: '平台缺陷',
  DATA_BINDING: '平台缺陷',
  REQUIREMENT: '额外要求',
};
```

`ITEM_TYPE_LABEL` / `ITEM_TYPE_HINT` 保留（详情页可以展示档位），但**文案要改**：

```diff
 export const ITEM_TYPE_LABEL: Record<ItemType, string> = {
-  RULE: '单句规则',
-  VARIANT: '整段变体',
+  RULE: '单句',
+  VARIANT: '整段',
 };
```

```diff
 export const ITEM_TYPE_HINT: Record<ItemType, string> = {
-  RULE: '≤120 字，以「- 」开头逐条列出，按 layers 投递',
-  VARIANT: '≤2000 字，人写的整段指令，进 plan + act（不进 reason）',
+  RULE: '≤200 字（超过会自动变成「整段」），以「- 」开头逐条列出，按 layers 投递',
+  VARIANT: '>200 字、≤2000 字；同样按 layers 投递 —— 段位不再由它决定',
 };
```

> ⚠️ `"进 plan + act（不进 reason）"` 这句**已经不成立**：后端删掉了
> "VARIANT 不进 reason"的硬编码，`layers` 现在是唯一真源。
> 早先两处规则并存，人手动给变体加 reason 层会出现"字段说进、代码不让进"。

#### 3.3 筛选器

`typeFilter` 保留（按长度档筛人很少用，但无害）。
**建议新增按 kind 语义筛**：

```ts
const INTENT_OPTIONS = [
  { value: 'defect', label: '平台缺陷' },
  { value: 'requirement', label: '额外要求' },
];
```

前端按 `item.kind` 分组过滤即可，不用改接口。

### 验收
1. 新建表单里没有「类型」下拉，换成「这条在说什么」；
2. 写 250 字并选「平台缺陷」→ 保存后列表标「平台缺陷」，预览里出现在 `[本平台已知缺陷]` 段；
3. 写 60 字并选「额外要求」→ 出现在 `[额外要求]` 段。

---

## 4. 预览用新字段：**原文** + **为什么没进**

### 现象
预览只显示"3 条 · 166 字"和一串正文卡片。用户点"预览"后常常问：
「我这条到底进没进？」「为什么没生效？」

### 后端改了什么

**① 预览走真实装配流程**

早先预览是自己算的（选完把各条长度加起来），而真装配还有段内配额
（缺陷 83% / 要求 50% / 范例 260 字）与总预算。所以预览会说"3 条 166 字"，
实际可能只进 2 条。**一个会说谎的预览比没有预览更糟。**

现在 `preview` 复用 `AssetGateway` 同一套代码，只不写库、不计数。

**② 返回 `block`：模型真正会读到的原文**

```jsonc
{
  "layer": "act", "scene": "page_generate_from_plan",
  "count": 3, "chars": 166, "maxLessons": 5,
  "lessons": [...],
  "block": "[本平台已知缺陷（必须避免…）]\n- ChartPro 没有 legendPosition…\n- 图表、表格…\n\n[额外要求]\n- 页面只保留一个图表网格…",
  "exemplarIds": [],
  "conflicts": []
}
```

**③ 传 `itemId` 时返回 `target.gates`：逐闸门回答"为什么没进"**

```jsonc
{
  "target": {
    "id": "6b0e3764…",
    "injected": false,
    "gates": [
      { "name": "active",    "passed": true,  "detail": "生效中" },
      { "name": "layer",     "passed": false, "detail": "投递层是 [act]，不含 plan" },
      { "name": "scene",     "passed": false, "detail": "场景白名单是 [page_generate, …]，不含 page_plan" },
      { "name": "keyword",   "passed": true,  "detail": "关键词闸门通过" },
      { "name": "component", "passed": true,  "detail": "组件闸门通过" },
      { "name": "selected",  "passed": false, "detail": "前面有闸门没过（最先失败的是 layer），本次不会注入" }
    ]
  }
}
```

六道闸门按**实际注入顺序**返回，第一个 `passed=false` 的就是答案。

### 改法

#### 4.1 弹窗里加「模型会读到的原文」折叠块

```tsx
{preview.value?.block ? (
  <details class="rounded-base border border-border-light bg-background-subtle/40 p-2.5">
    <summary class="cursor-pointer text-[11.5px] text-foreground-secondary">
      模型会读到的原文（{preview.value.chars} 字）
    </summary>
    <pre class="m-0 mt-2 whitespace-pre-wrap font-mono text-[11px] leading-4 text-foreground-emphasis">
      {preview.value.block}
    </pre>
  </details>
) : null}
```

这是**唯一能自证"注入真的发生了"**的东西。只看条数没有说服力。

#### 4.2 每行加「为什么没进」

列表行（生效中段）加一个入口，打开预览时带上 `itemId`：

```tsx
<Button
  class={smallButtonClass}
  onClick={() => openPreview(item)}   // ← 已在传，但弹窗里没用上
>
  预览
</Button>
```

`ItemsPreviewDialog` 新增 prop `targetId?: string`，请求时带上：

```ts
preview.value = await previewItemsApi({
  layer: layer.value,
  scene: sceneOf(layer.value),
  message: message.value.trim() || DEFAULT_MESSAGE,
  ...(props.targetId ? { itemId: props.targetId } : {}),
});
```

然后渲染 `target.gates`（`✓` / `✗` + detail）：

```tsx
{preview.value?.target ? (
  <div class="flex flex-col gap-1 rounded-base border border-border-light px-3 py-2">
    <span class="text-[11.5px] font-medium">
      {preview.value.target.injected ? '这条本次会注入' : '这条本次不会注入'}
    </span>
    {preview.value.target.gates.map((gate) => (
      <span key={gate.name} class={gate.passed ? 'text-foreground-secondary' : 'text-warning'}>
        {gate.passed ? '✓' : '✗'} {GATE_LABEL[gate.name]} — {gate.detail}
      </span>
    ))}
  </div>
) : null}
```

```ts
const GATE_LABEL: Record<string, string> = {
  exists: '项是否存在',
  active: '是否生效',
  layer: '投递层',
  scene: '场景白名单',
  keyword: '关键词闸门',
  component: '组件闸门',
  selected: '是否排进条数上限',
};
```

#### 4.3 弹窗默认层跟着入口行走（已有，确认一下）

`openPreview(item)` 里 `previewLayer.value = item?.layers[0] ?? 'act'` —— 对。
但对"为什么没进"这个场景，用户往往想问**别的层**，所以要保证层切换时带上 `targetId` 重新请求。

### 验收
1. 预览弹窗能展开看到原文，且原文里能看到两段标题；
2. 从「平台缺陷」那条点预览 → plan 层显示 `✗ 投递层 … 不含 plan`；
3. 切到 act 层 → 显示 `✓ 这条本次会注入`。

---

## 5. 总览「待处理」改读 `pending.items`

`overview` 的 `pending` 段现在同时给两个字段：

```json
{ "items": 0, "suggestions": 0, "recentTasks": [...], "activeTask": null }
```

| 字段 | 说明 |
|---|---|
| `items` | **新**：items 里 `status=pending` 的条数（现在唯一的"待处理"口径） |
| `suggestions` | **已废弃**，值等于 `items`，只为不破坏现有渲染而保留 |

**改法**：总览"待处理"那一格改读 `pending.items`，文案「待处理的项」。
`suggestions` 会在下一轮清理时删掉。

---

## 6. 顺带：修了一个会插重复项的数据 bug（前端可能已看到过）

`migrate-quality-items.js` 用 `'item:lesson:' + dedupKey` 作键（多了一层 `lesson:`），
而挖掘器用 `'item:metric:' + signature`。两者不相等 → 第一次跑挖掘就插了一条
**正文完全一样**的重复项。

已修（`scripts/fix-item-dedupkey.js`）：归一化 + 合并，库里 **8 → 7 条，重复 0**。
如果你在页面上看到过两条一模一样的 `ChartPro 没有 legendPosition…`，现在只剩一条了。

---

## 7. 本轮不需要改的（已就绪）

| 项 | 状态 |
|---|---|
| `warningRate`（警示率） | summary / trend 都有，KPI 卡已用 |
| 趋势图 `fingerprintHash` 取众数 | 后端已修，26/27 已合并成一段；tooltip 去重补丁见 `GrowthTrendPanel-tooltip-dedupe.md` |
| `cap:*` 能力断言 | 已接入，出现在 `checks` 里；不影响 `usableRate` / `requirementRate` |
| `items/preview` `items/effects` `items/refresh` | 都 `code=0` |
| `capability-rules/dry-run` | `code=0`（对历史基线 10 条回放，抓到 P2-G10 一条真偏差） |

---

## 8. 一次性验收脚本

```bash
TOKEN=$(curl -s -X POST http://127.0.0.1:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}' | jq -r '.data.token')

# 1. 已删接口应返回 1100（不是 5000，不是 404 HTML）
curl -s -H "Authorization: Bearer $TOKEN" \
  http://127.0.0.1:8080/api/ai/quality/suggestions | jq '.code'    # 期望 1100

# 2. 总览 pending 有新字段
curl -s -H "Authorization: Bearer $TOKEN" \
  'http://127.0.0.1:8080/api/ai/quality/overview?days=7' | jq '.data.pending'

# 3. 已停用项都带 canActivate / history
curl -s -H "Authorization: Bearer $TOKEN" \
  'http://127.0.0.1:8080/api/ai/quality/items?status=retired' \
  | jq '.data.list[] | {id, retiredReason, canActivate, cannotActivateReason, revivedCount}'

# 4. 预览带原文 + 逐闸门
ID=$(curl -s -H "Authorization: Bearer $TOKEN" \
  'http://127.0.0.1:8080/api/ai/quality/items?status=active' \
  | jq -r '.data.list[] | select(.kind=="UNKNOWN_PROP") | .id' | head -1)

curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  http://127.0.0.1:8080/api/ai/quality/items/preview \
  -d "{\"layer\":\"plan\",\"scene\":\"page_plan\",\"message\":\"做一个持仓明细页面\",\"itemId\":\"$ID\"}" \
  | jq '{count, chars, injected: .target.injected, block, gates: .target.gates}'
```

---

## 9. 建议的改动顺序

1. **删 suggestions**（10 分钟，清掉 4 个报错）
2. **已停用加恢复**（30 分钟，改 3 处文案 + 1 个按钮）
3. **preview 加原文与 gates**（1 小时，这是"为什么没生效"的唯一答案）
4. **类型改语义**（1 小时，表单 + 标签 + 文案）
5. 总览 `pending.items`（5 分钟）

前三项做完，你之前问的"没生效""能不能复活"就都有界面答案了。
