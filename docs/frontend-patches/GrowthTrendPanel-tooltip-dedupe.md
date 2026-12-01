# 前端补丁：质量趋势图 tooltip 里出现多组重复的「零校验错误率 / 警示率」

> 现象（2026-12-01，`/admin/ai-quality` → 质量）：
> 鼠标悬停趋势图，tooltip 里出现 **3～5 组**「零校验错误率 / 警示率」，
> 图例只有 2 个，但 tooltip 列了 6～10 行。
>
> 文件：`src/views/ai-quality/components/GrowthTrendPanel.tsx`

---

## 一、根因（两个因素叠加）

### 1. 后端：每天的指纹取了「当天最后一条」，导致几乎每天都是一个新指纹

`EvalGrowthServiceImpl.trend()` 原来写的是：

```java
point.put("fingerprintHash", dayRows.get(dayRows.size() - 1).getFingerprint());
```

而**指纹里包含 `scene`**（`model|promptVersion|scene|contract|lessons|variants`），
同一天里通常混着 `page_generate` / `page_modify` / `page_generate_from_plan`，
于是"当天最后跑的是哪个场景"决定了这一天的指纹 —— 每天都不一样。

实测（`days=10`，5 个有数据的日子）：

```
2026-11-21 fp=9d65d3c   2026-11-23 fp=17e8fd7   2026-11-24 fp=159a25af
2026-11-26 fp=337fd894  2026-11-27 fp=f10f7f5c   ← 5 个点 = 5 个不同指纹
```

→ 前端 `segments` 把每个点切成**独立的一段** → 5 段。
（顺带说明：折线因此也退化成一堆孤立的点，屏幕上只有点、没有线。）

**这一半已修**（后端）：改成取当天**主指纹**（众数，平票取字典序最小），
并新增 `mixedCondition` 区分「跨天条件变了」与「某天内部就不统一」。

修后同一份数据：

```
2026-11-21 fp=9d65d3c   2026-11-23 fp=17e8fd7   2026-11-24 fp=381b289c
2026-11-26 fp=337fd894  2026-11-27 fp=337fd894   ← 26/27 合并成一段，终于有线
```

### 2. 前端：一段 = 两条 series，tooltip 按 series 逐行输出

```ts
const lineSeries = segments.value.flatMap((segment, index) => [ {...零校验错误率}, {...警示率} ]);
```

N 段 → 2N 条 series。**图例会自动按名字去重（所以只显示 2 个）**，
但 ECharts 的 `trigger: 'axis'` tooltip 是**每条 series 一行**，不会去重。
于是 4 段 → 8 行 → 看起来像 3～4 组重复。

> 这不是"数据重复"，是"同一条曲线被画成了 N 段，tooltip 如实列了 N 条"。
> 视觉上必须合并。

---

## 二、补丁 A（默认，保留断线语义）

只改 tooltip：同名 series 合并，只保留当天**有值**的那条。

### 2.1 在模块顶部（`import` 之后）加一行常量

```ts
/** tooltip 里指标的固定顺序：与 series 的生成顺序一致，避免分段时行序跳动 */
const METRIC_NAMES = ['零校验错误率', '警示率'] as const;
```

### 2.2 替换 `useECharts` 里的 tooltip

```diff
       return {
         grid: { left: 8, right: 40, top: 30, bottom: 4, containLabel: true },
-        tooltip: { trigger: 'axis' },
+        tooltip: {
+          trigger: 'axis',
+          // 一个指标可能被拆成多条 series：指纹一变就切段（见 segments）。
+          // ECharts 的 axis tooltip 会**每条 series 各列一行**，于是 4 段就出现
+          // 4 组「零校验错误率 / 警示率」，看起来像重复 bug。
+          // 这里按指标名合并：同名的只保留当天**有值**的那条（其余是 null）。
+          formatter: (params: unknown) => {
+            const list = (Array.isArray(params) ? params : [params]) as Array<{
+              axisValue?: string;
+              seriesName?: string;
+              value?: unknown;
+              marker?: string;
+            }>;
+            const date = list[0]?.axisValue ?? '';
+            const picked = new Map<string, { marker?: string; value: number }>();
+            list.forEach((item) => {
+              const name = item.seriesName;
+              const raw = item.value;
+              if (!name || raw == null || raw === '-') return;
+              const num = Number(raw);
+              if (Number.isNaN(num)) return;
+              if (!picked.has(name)) picked.set(name, { marker: item.marker, value: num });
+            });
+            if (!picked.size) return `${date}<br/>无样本`;
+            const rows = METRIC_NAMES.filter((name) => picked.has(name)).map((name) => {
+              const hit = picked.get(name)!;
+              return `${hit.marker ?? ''}${name}&nbsp;&nbsp;<b>${hit.value}%</b>`;
+            });
+            return `${date}<br/>${rows.join('<br/>')}`;
+          },
+        },
         legend: { top: 0, right: 0, itemWidth: 14, itemHeight: 6 },
```

**效果**：tooltip 永远 2 行；图例、断线、markLine 断点线全部不变。

---

## 三、补丁 B（可选，让"趋势"真的连成线）

补丁 A 之后，如果当天指纹天天变，图上仍然是**一堆孤立的点** ——
因为每段只有 1 个点，`connectNulls: false` 自然画不出线。

如果希望"看到趋势方向、变化点用虚线标出"，把 `lineSeries` 整体替换成：

```ts
/** 指纹变化日：这些日期要画竖虚线，提示"跨过它前后不可比" */
const changeDates = segments.value
  .slice(1)
  .map((segment) => segment[0]?.date)
  .filter((date): date is string => !!date);

const pickOf = (pick: (point: GrowthTrendPoint) => number | null) =>
  dates.map((date) => {
    const point = pointByDate.value.get(date);
    const rate = point ? pick(point) : null;
    return rate == null ? null : Math.round(rate * 1000) / 10;
  });

const breakLine = {
  silent: true,
  symbol: 'none',
  label: { show: false },
  lineStyle: { type: 'dashed' as const, width: 1, color: 'var(--border-color-strong, #a1a1aa)' },
  data: changeDates.map((date) => ({ xAxis: date })),
};

const lineSeries = [
  {
    type: 'line' as const, smooth: true, showSymbol: true,
    symbolSize: sparse ? 8 : 6, connectNulls: false,
    name: '零校验错误率',
    data: pickOf((point) => point.structureRate ?? point.errorFreeRate),
    color: structureColor,
    lineStyle: { width: 2, color: structureColor },
    itemStyle: { color: structureColor },
    markLine: breakLine,
  },
  {
    type: 'line' as const, smooth: true, showSymbol: true,
    symbolSize: sparse ? 8 : 6, connectNulls: false,
    name: '警示率',
    data: pickOf((point) => point.warningRate),
    color: warningColor,
    lineStyle: { width: 2, type: 'dashed' as const, color: warningColor },
    itemStyle: { color: warningColor },
  },
];
```

**收益**：series 恒为 2 条，tooltip 天然不重复（补丁 A 可省），折线连续可读。
**代价**：跨过指纹变化日的连线**严格来说不可比** —— 所以变化日必须有竖虚线 + 保留
底部那句「窗口内生成条件变过」的提示。这是"可读性 vs 严格性"的取舍，需要产品确认。

---

## 四、验证

```bash
# 1. 后端已返回新字段（主指纹 + mixedCondition）
curl -s "http://127.0.0.1:8080/api/ai/eval/growth/trend?days=10&includeEval=false" \
  -H "Authorization: Bearer $TOKEN" | jq '.data.points[] | {date, fingerprintHash, mixedCondition}'
```

期望：`2026-11-26` 与 `2026-11-27` 的 `fingerprintHash` **相同**（`337fd894`）。

前端：

1. 打开 `/admin/ai-quality` → 质量；
2. 悬停任意有数据的日期 → tooltip **只有 2 行**；
3. 图例仍是 2 项，点击能同时隐藏/显示该指标的全部分段；
4. 底部「最新点 …」与切换天数后行数不跳变。

---

## 五、备注

- 指纹里**包含 `scene`** 这件事本身值得再议：场景是"切片"，不是"生成条件"。
  去掉它会让同一天的指纹更稳，但也会让"某天全是 page_plan、另一天全是 page_generate"
  这种真实差异被连成一条线。**本次没有改**，留作单独决策。
- `mixedCondition` 是新字段：某天内部出现了多个指纹。可以在 tooltip 里补一句
  「当天混合了多个场景」，但非必需。
