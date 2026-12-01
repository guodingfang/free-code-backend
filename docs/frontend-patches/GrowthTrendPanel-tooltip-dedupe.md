# 前端补丁：质量趋势 tooltip 出现多组重复的「零校验错误率 / 警示率」

> 现象（2026-12-01，`/admin/ai-quality` → 质量）：
> 悬停趋势图，tooltip 里出现 **3～5 组**「零校验错误率 / 警示率」；图例只有 2 个。
> 同时图上**只有孤立的点、连不成线**。
>
> 文件：`src/views/ai-quality/components/GrowthTrendPanel.tsx`
> 结论：**一次改动同时解决这两件事**（见下方"补丁"）。

---

## 一、根因（两个因素叠加）

### 1. 后端：每天的指纹取了"当天最后一条"，几乎每天都是新指纹

`EvalGrowthServiceImpl.trend()` 原来写的是：

```java
point.put("fingerprintHash", dayRows.get(dayRows.size() - 1).getFingerprint());
```

而**指纹里包含 `scene`**（`model|promptVersion|scene|contract|lessons|variants`），
同一天里通常混着 `page_generate` / `page_modify` / `page_generate_from_plan`，
于是"当天最后跑的是哪个场景"决定了这天的指纹 —— 每天都不一样。

实测（`days=10`，5 个有数据的日子）：

```
修前  11-21 9d65d3c   11-23 7a83dae1  11-24 159a25af  11-26 337fd894  11-27 f10f7f5c
                                                                    ↑ 5 个点 = 5 个指纹
```

→ 前端 `segments` 把每个点切成**独立一段** → 5 段 → 每段只有 1 个点 →
`connectNulls: false` 画不出线，屏幕上只剩孤立的点。

### 2. 前端：一段画两条 series，tooltip 按 series 逐行输出

```ts
const lineSeries = segments.value.flatMap((segment, index) => [ {...零校验错误率}, {...警示率} ]);
```

N 段 → 2N 条 series。**图例按名字自动去重（所以只显示 2 个）**，
但 `trigger: 'axis'` 的 tooltip 是**每条 series 一行**，不去重：
4 段 = 8 行 ≈ 4 组重复。

> 不是"数据重复"，是"同一条曲线被切成 N 段，tooltip 如实列了 N 条"。

### 3. 后端这一半已修（`71c83a7`）

改成取当天**主指纹**（众数，平票取字典序最小），并新增 `mixedCondition`：

```
修后  11-21 9d65d3c   11-23 17e8fd7   11-24 381b289c   11-26 337fd894  11-27 337fd894
                                                                    ↑ 26/27 合并成一段
```

`fingerprintChanged` 的口径也从"按行比"改成"按天比"——
按行比时一天里就有 9 个不同指纹，那句"条件变过"天天出现，人就会学会忽略它。

---

## 二、补丁（A+B 一起，前端只需贴这一次）

**设计**：不再用"多条 series 拼分段"，改成**两条连续折线 + 变化日期画竖虚线**。

- series 恒为 2 条 → tooltip 天然 2 行，不会再有重复；
- 折线连成线，能看出方向；
- 指纹变化日用竖虚线标出，底部"前后不可比"的提示保留 —— **可读但不撒谎**；
- 缺失日仍然是 `null`（断开），不补 0。

### 2.1 替换 `useECharts` 里的这一段

把原文件第 113～162 行（`/** 某一层指标…` 开头，到 `lineSeries` 的 `});` 结束）
整段替换为：

```ts
      /**
       * 指纹变化日：这些日期要画竖虚线，提示「跨过它前后不可比」。
       * 原来是把每天切成独立一段来"断线"，但指纹几乎天天变，
       * 结果只剩孤立的点、tooltip 还被拆成 N 组重复行。
       */
      const changeDates = segments.value
        .slice(1)
        .map((segment) => segment[0]?.date)
        .filter((date): date is string => !!date);

      /** 整条日期轴上的取值：缺数据是 null（断线，不补 0） */
      const pickOf = (pick: (point: GrowthTrendPoint) => number | null) =>
        dates.map((date) => {
          const point = pointByDate.value.get(date);
          const rate = point ? pick(point) : null;
          return rate == null ? null : Math.round(rate * 1000) / 10;
        });

      const breakLine = {
        silent: true,
        symbol: 'none' as const,
        label: { show: false },
        lineStyle: {
          type: 'dashed' as const,
          width: 1,
          color: 'var(--border-color-strong, #a1a1aa)',
        },
        // 多个变化日 = 多条竖虚线，都挂在第一条指标上，避免画两遍
        data: changeDates.map((date) => ({ xAxis: date })),
      };

      const lineSeries = [
        {
          type: 'line' as const,
          smooth: true,
          showSymbol: true,
          symbolSize: sparse ? 8 : 6,
          connectNulls: false,
          name: '零校验错误率',
          data: pickOf((point) => point.structureRate ?? point.errorFreeRate),
          color: structureColor,
          lineStyle: { width: 2, color: structureColor },
          itemStyle: { color: structureColor },
          markLine: breakLine,
        },
        {
          type: 'line' as const,
          smooth: true,
          showSymbol: true,
          symbolSize: sparse ? 8 : 6,
          connectNulls: false,
          name: '警示率',
          // 警示率只在成功样本上有意义；缺失保持 null
          data: pickOf((point) => point.warningRate),
          color: warningColor,
          lineStyle: { width: 2, type: 'dashed' as const, color: warningColor },
          itemStyle: { color: warningColor },
        },
      ];
```

`tooltip: { trigger: 'axis' }` **不用改** —— 两条 series 就是两行。

### 2.2 删掉不再使用的 `segmentIndexByDate`

原文件第 59～65 行那个 computed 只被上面删掉的 `dataOf` 使用，
留着会被 lint 判成未使用变量：

```diff
-    const segmentIndexByDate = computed(() => {
-      const map = new Map<string, number>();
-      segments.value.forEach((segment, index) => {
-        segment.forEach((point) => map.set(point.date, index));
-      });
-      return map;
-    });
-
```

`segments` 本身**保留** —— `changeDates` 还要用它找变化日。

### 2.3 标题旁那句说明要跟着改（否则文案和行为不一致）

```diff
             <span class="text-[11px] leading-4 text-foreground-disabled">
-              按天聚合；生成条件（模型 / prompt / 场景）变化处会断开，没有生成的那天不补 0
+              按天聚合；生成条件（模型 / prompt / 场景）变化处标竖虚线，没有生成的那天不补 0
             </span>
```

底部那句「窗口内生成条件（模型 / prompt / 场景）变过，前后两段不可比。」**保留不动**。

---

## 三、验证

### 后端（已生效，可直接 curl）

```bash
curl -s "http://127.0.0.1:8080/api/ai/eval/growth/trend?days=10&includeEval=false" \
  -H "Authorization: Bearer $TOKEN" \
  | jq '.data.points[] | {date, fingerprintHash, mixedCondition}'
```

期望：`2026-11-26` 与 `2026-11-27` 的 `fingerprintHash` **相同**（`337fd894`）。

### 前端

1. 打开 `/admin/ai-quality` → 质量；
2. 悬停任意日期 → tooltip **恰好 2 行**（零校验错误率 / 警示率）；
3. 图例 2 项，点击能同时隐藏该指标；
4. 11-26 → 11-27 之间**有线**（两段同指纹）；
5. 指纹变化日（11-23 / 11-24 / 11-26）各有一条**竖虚线**；
6. 缺失日（11-22 / 11-25 / 11-28…）折线断开、x 轴日期标灰；
7. 底部「最新点 …」与切换天数后不报错。

> 兼容性：`mixedCondition` 是本轮新增字段，前端不读也不影响。

---

## 四、如果以后还要"真断线"

当前选择是"连线 + 竖虚线"，因为指纹几乎天天变、真断线会让图变成一堆点。
若将来数据稳定下来、希望严格断开，回到"多 series 分段"时**必须**同时给 tooltip 加
同名合并 formatter，否则重复行会再次出现：

```ts
tooltip: {
  trigger: 'axis',
  formatter: (params: unknown) => {
    const list = (Array.isArray(params) ? params : [params]) as Array<{
      axisValue?: string; seriesName?: string; value?: unknown; marker?: string;
    }>;
    const date = list[0]?.axisValue ?? '';
    const picked = new Map<string, { marker?: string; value: number }>();
    list.forEach((item) => {
      const raw = item.value;
      if (!item.seriesName || raw == null || raw === '-') return;
      const num = Number(raw);
      if (Number.isNaN(num) || picked.has(item.seriesName)) return;
      picked.set(item.seriesName, { marker: item.marker, value: num });
    });
    if (!picked.size) return `${date}<br/>无样本`;
    const order = ['零校验错误率', '警示率'];
    return `${date}<br/>` + order
      .filter((name) => picked.has(name))
      .map((name) => {
        const hit = picked.get(name)!;
        return `${hit.marker ?? ''}${name}&nbsp;&nbsp;<b>${hit.value}%</b>`;
      })
      .join('<br/>');
  },
}
```

---

## 五、留作单独决策

指纹里**包含 `scene`** 这件事本身值得再议：场景是"切片"，不是"生成条件"。
去掉它，同一天的指纹会更稳、分段更少；代价是把
"某天全是 page_plan、另一天全是 page_generate"这种真实差异连成一条线。
**本次没有改** —— 改它等于改"可比性"的定义，需要产品确认。
