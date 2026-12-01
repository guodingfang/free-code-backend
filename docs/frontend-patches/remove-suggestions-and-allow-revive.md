# 前端补丁：去掉自成长的「改进建议」段；已停用项加「恢复」

> 时间：2026-12-01
> 涉及：`src/views/ai-quality/tabs/EvolveTab.tsx`、`src/api/modules/aiQuality.ts`、
> `src/views/ai-quality/components/ItemsPanel.tsx`（已停用段）

---

## 一、为什么要去掉「改进建议」

实测结论：**它在当前数据上只产出过 1 条，而且那条是废的。**

### 1.1 四个桶三个从未触发过

建议的生成阈值是 `hit >= 3`，读 `GenMetricAttribution` 的归因桶。
30 天真实数据（439 个成功样本）：

```json
{"structure":15, "contract":0, "requirement":0, "resource":0, "timeout":0, "random":2}
```

`CONTRACT_FIX` / `RESOURCE_SYNC` / `CONFIG_FIX` 三类 **30 天里命中 0 次**，
代码写了但从未产出过任何一条建议。

### 1.2 唯一有数据的那类已被 items 更好覆盖

唯一一条（`structure` 桶，挂 6 天没人动）：

```
标题：结构校验失败（11 次）
证据：CHILD_TYPE ×5；SCHEMA_SHAPE ×4；UNKNOWN_DICT ×1
动作：提出一条变体，把高频失败的结构约束写进附加要求；先用规则试跑验证影响面，再跑 A/B
```

三个问题：

1. **它说"再跑 A/B"，而 A/B 已经删了** —— 指引是错的；
2. **它说不出该写什么**：只给了"结构校验失败 11 次"，人看完不知道该改哪句；
3. **items 的挖掘器已经做对了**：同一批失败签名会被挖成可直接注入的具体规则
   （例如 `ChartPro 没有 legendPosition 这个属性，不要写…`、
   `图表、表格、指标卡这类数据组件必须绑定数据来源…`）。

### 1.3 它的效果度量方法本身站不住

采纳一条建议后对比 `structureRate`（全量结构合法率）——
这是用整个样本总体的波动去量单条改动，信号完全被噪声淹没。
items 的做法是按 `targetCodes` 分注入组 / 基线组，粒度细得多。

### 1.4 而且归因数字在「质量」页已经有了

`GenMetricAttribution` 的桶本来就在质量页的归因图里展示。
建议队列是**同一批数字的第二次展示**，附加价值只有"阈值 ≥3 时生成一句文案"。

**结论**：`POST/GET /api/ai/quality/suggestions*` 五个端点已删除，
`ai_quality_suggestions` 集合已 drop（删前那条数据：`structure:structure` / PENDING / 11-24 创建）。

---

## 二、前端要改三处

### 2.1 `EvolveTab.tsx`：去掉 `suggestions` 段

```diff
 import { defineComponent, ref } from 'vue';
 import ExemplarTab from './ExemplarTab';
 import ItemsPanel from '../components/ItemsPanel';
 import Segment, { type SegmentItem } from '../components/Segment';
-import SuggestionQueue from '../components/SuggestionQueue';

 const SEGMENTS: SegmentItem[] = [
   // 台账是这一页的全部：所有能改生成行为的东西只有 /quality/items 一个来源
   { label: '台账', value: 'items' },
-  // 建议队列是 auto-suggestion 的入口（采纳后转成 items），不是第二套注入机制
-  { label: '改进建议', value: 'suggestions' },
   // 范例池是知识语料（检索侧），由知识域维护
   { label: '范例池', value: 'exemplars' },
 ];
```

```diff
     return () => (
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
     );
```

`SuggestionQueue.tsx` 组件文件可以一并删除（没有其它引用）。

> **为什么不保留"只留三个运维待办"的版本**：那三个桶 30 天命中 0 次，
> 留着等于留一个空壳；而且真出现时，归因图已经能看到。
> 如果以后 `resource` / `timeout` 真的起来，再按需加回，而不是现在先占一个页签名。

### 2.2 `src/api/modules/aiQuality.ts`：删掉 5 个方法

```diff
-export function generateSuggestionsApi(...)
-export function getSuggestionsApi(...)
-export function getSuggestionStatsApi()
-export function decideSuggestionApi(...)
-export function writebackSuggestionsApi()
```

**保留** `getQualityOverviewApi` —— 它的 `pending.suggestions` 字段还在（见下）。

### 2.3 总览「待处理」：读 `pending.items`

后端 `overview` 的 `pending` 段改成了：

```json
{ "items": 0, "suggestions": 0, "recentTasks": [...], "activeTask": null }
```

| 字段 | 说明 |
|---|---|
| `items` | **新**：items 里 `status=pending` 的条数（现在唯一的"待处理"口径） |
| `suggestions` | **已废弃**，值等于 `items`，只为不破坏现有渲染而保留 |

请把总览里"待处理"那一格改成读 `pending.items`，文案改成「待处理的项」。
`pending.suggestions` 会在下一轮清理时删掉。

---

## 三、顺便加：已停用项现在可以「恢复」

### 3.1 后端行为变更（已上线）

`POST /api/ai/quality/items/{id}/decide {"action":"activate"}` **对 retired 项不再返回 1200**。

唯一的例外是 `retiredReason = "graduated"`（已固化进 `system.md`），
复活会和 prompt 文件重复注入，仍返回 1200，文案里写明了原因。

复活时后端会：
- 重置观测窗口（`activatedAt = now`、`verdict = pending`、清空 `baselineRate` / `effectRate` /
  `effectSamples` / `effectiveStreak`）—— 不重置的话旧基线会让它第二天又被机器停掉；
- `revivedCount + 1`，写 `history`。

### 3.2 用新字段决定按钮，不要自己拼规则

`Item` 新增四个字段：

| 字段 | 用途 |
|---|---|
| `canActivate` | **布尔**，后端算好的"这条现在能不能启用" |
| `cannotActivateReason` | 不能启用时的原因文案（直接显示，不要自己编） |
| `history` | `[{event, at, by, reason}]`，最多 20 条。`event ∈ activated / retired / revived / ignored` |
| `revivedCount` / `lastRevivedAt` / `lastRevivedBy` | 复活次数与最后一次 |

**`canActivate` 的三种 false 原因**：
"已在生效中" / "已固化进系统提示（graduated），启用会与 system.md 重复注入" / "还没有可注入正文，请先补一句"。

> 为什么由后端给：状态规则一旦有两份实现，迟早出现"按钮可点但接口报 1200"。

### 3.3 已停用段的改法

```diff
-  // 已停用：没有恢复按钮（状态机不允许）
-  <Button disabled>已停用</Button>
+  <div class="flex items-center gap-2">
+    <Button onClick={() => onDecide(item.id, 'activate')} disabled={!item.canActivate}
+            title={item.cannotActivateReason ?? undefined}>
+      恢复
+    </Button>
+    {item.revivedCount > 0 ? (
+      <span class="text-[11px] text-foreground-disabled">
+        已恢复 {item.revivedCount} 次{item.lastRevivedBy ? `，最近由 ${item.lastRevivedBy}` : ''}
+      </span>
+    ) : null}
+  </div>
```

`retiredReason` 的文案表要补两条：

| reason | 文案 |
|---|---|
| `rejected-on-propose` | 提出时即被拒 |
| `graduated` | 已固化进系统提示（**恢复按钮必须置灰**，`canActivate=false` 会自动处理） |

### 3.4 生命周期时间线（可选，但很便宜）

`history` 已经有了，已停用项里可以直接渲染成一行小字：

```
激活(11-30 admin) → 停用(12-01 auto：效果回退) → 恢复(12-01 admin)
```

这是"这条为什么停过两次"的唯一答案 —— 之前禁止复活就是为了保住这条信息，
现在信息由 `history` 承载，功能就不必被限制了。

---

## 四、验证

```bash
TOKEN=...   # admin/admin123

# 1. 旧接口已删（应为 404 语义，而不是 200）
curl -s -o /dev/null -w '%{http_code}\n' \
  -H "Authorization: Bearer $TOKEN" \
  http://127.0.0.1:8080/api/ai/quality/suggestions

# 2. 总览 pending 有新字段
curl -s -H "Authorization: Bearer $TOKEN" \
  'http://127.0.0.1:8080/api/ai/quality/overview?days=7' | jq '.data.pending'

# 3. items 每行都有 canActivate
curl -s -H "Authorization: Bearer $TOKEN" \
  'http://127.0.0.1:8080/api/ai/quality/items?status=retired' \
  | jq '.data.list[] | {id, retiredReason, canActivate, cannotActivateReason, revivedCount}'
```

页面：

1. 自成长只剩两个段：**台账 / 范例池**；
2. 已停用项每行有「恢复」按钮（`graduated` 那条置灰并有 tooltip）；
3. 点「恢复」→ 该条跳到"生效"段，`verdict=pending`、`injectionCount` **不清零**（累计值）；
4. 恢复后再看详情，`revivedCount=1`、`history` 有 `revived` 那条记录。
