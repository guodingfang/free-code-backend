package com.free.common.schema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 两份结构事实的差分：{@code finalFacts − aiFacts}。
 * <p>
 * <b>它是整个自成长/评测闭环的支点</b>，因为它是「不该有什么」的**唯一**来源：
 * <ul>
 *   <li>单个成功样本只能推出「有什么」（{@code requiredTypes} / {@code minTableColumns}）；</li>
 *   <li>一对样本能推出「不该有什么」：AI 写了 3 个 {@code Button}、人删光了 → 这个场景不要 Button。</li>
 * </ul>
 *
 * <h3>只比结构，不比布局</h3>
 * 比的是**类型、数量、引用、父子关系、series**，不比坐标 / 尺寸 / 颜色 / 层级顺序。
 * 理由：人拖动元素、改标题文字是家常便饭，那些不产生任何"要求"。
 * 一旦把布局算进 diff，每条样本都会有几十处差异，派生出的断言全是噪声。
 *
 * <h3>方向约定</h3>
 * {@code removed} = AI 有、最终版没有（人**删掉**的）；
 * {@code added}   = AI 没有、最终版有（人**补上**的）。
 * 两者都能变成断言，但语义不同：
 * <ul>
 *   <li>{@code removed} → {@code forbidden*}："这个场景不需要它"</li>
 *   <li>{@code added}   → {@code required*}（人补上的东西，才更能说明需求要求它有）</li>
 * </ul>
 */
public record SchemaDiff(
        List<String> typesRemoved,
        List<String> typesAdded,
        List<String> seriesRemoved,
        List<String> seriesAdded,
        List<String> apisRemoved,
        List<String> apisAdded,
        List<String> dictsRemoved,
        List<String> dictsAdded,
        List<String> varsRemoved,
        List<String> varsAdded,
        List<String> dataSourcesRemoved,
        List<String> dataSourcesAdded,
        List<String> childPairsRemoved,
        List<String> childPairsAdded,
        int columnDelta,
        int dataCardDelta,
        int chartGridDelta,
        /**
         * 改动规模：类型增删数 + 引用变更数 + 父子关系变更数。
         * <p>
         * 用于质量页的「人工改动幅度」指标 —— 它是**唯一**能量化"人改了多少"的数。
         * 不把数量差（列数/卡片数）算进来：那几项单独看，混进来会让规模失去可比性
         * （一个页面从 3 列改到 6 列，是 +3 个类型变更还是 +3 个列？两种口径混在一起没意义）。
         */
        int magnitude) {

    /** 空差分：两份完全一致，或其中一份缺失 */
    public static SchemaDiff empty() {
        return new SchemaDiff(List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(),
                0, 0, 0, 0);
    }

    /**
     * 计算差分。
     * <p>
     * {@code aiFacts} 为空（手搭页面 / 初稿解析失败）时返回空差分，
     * 而不是把最终版的所有东西都算成 "added" —— 那会派生出一堆
     * 「人补上了 X」的假断言，而实际上是"我们压根没有初稿可比"。
     */
    public static SchemaDiff of(SchemaFacts aiFacts, SchemaFacts finalFacts) {
        if (aiFacts == null || finalFacts == null) {
            return empty();
        }
        List<String> typesRemoved = minus(aiFacts.types(), finalFacts.types());
        List<String> typesAdded = minus(finalFacts.types(), aiFacts.types());
        List<String> seriesRemoved = minus(aiFacts.seriesTypes(), finalFacts.seriesTypes());
        List<String> seriesAdded = minus(finalFacts.seriesTypes(), aiFacts.seriesTypes());
        List<String> apisRemoved = minus(aiFacts.apiUrls(), finalFacts.apiUrls());
        List<String> apisAdded = minus(finalFacts.apiUrls(), aiFacts.apiUrls());
        List<String> dictsRemoved = minus(aiFacts.dictTypes(), finalFacts.dictTypes());
        List<String> dictsAdded = minus(finalFacts.dictTypes(), aiFacts.dictTypes());
        List<String> varsRemoved = minus(aiFacts.declaredVariableCodes(),
                finalFacts.declaredVariableCodes());
        List<String> varsAdded = minus(finalFacts.declaredVariableCodes(),
                aiFacts.declaredVariableCodes());
        List<String> dsRemoved = minus(aiFacts.dataSourceCodes(), finalFacts.dataSourceCodes());
        List<String> dsAdded = minus(finalFacts.dataSourceCodes(), aiFacts.dataSourceCodes());
        List<String> childRemoved = minus(aiFacts.childPairs(), finalFacts.childPairs());
        List<String> childAdded = minus(finalFacts.childPairs(), aiFacts.childPairs());

        int magnitude = typesRemoved.size() + typesAdded.size()
                + apisRemoved.size() + apisAdded.size()
                + dictsRemoved.size() + dictsAdded.size()
                + varsRemoved.size() + varsAdded.size()
                + dsRemoved.size() + dsAdded.size()
                + childRemoved.size() + childAdded.size();

        return new SchemaDiff(typesRemoved, typesAdded, seriesRemoved, seriesAdded,
                apisRemoved, apisAdded, dictsRemoved, dictsAdded,
                varsRemoved, varsAdded, dsRemoved, dsAdded,
                childRemoved, childAdded,
                finalFacts.columnCount() - aiFacts.columnCount(),
                finalFacts.dataCardCount() - aiFacts.dataCardCount(),
                finalFacts.chartGrids() - aiFacts.chartGrids(),
                magnitude);
    }

    private static List<String> minus(Set<String> left, Set<String> right) {
        Set<String> result = new LinkedHashSet<>();
        if (left == null) {
            return List.of();
        }
        Set<String> rightSet = right == null ? Set.of() : right;
        for (String item : left) {
            if (item != null && !rightSet.contains(item)) {
                result.add(item);
            }
        }
        return List.copyOf(result);
    }

    /** 是否没有任何结构变化（两份完全一致，或没有初稿可比） */
    public boolean isEmpty() {
        return magnitude == 0 && columnDelta == 0 && dataCardDelta == 0 && chartGridDelta == 0;
    }

    /**
     * 一行人话的摘要，给候选审核界面直接显示。
     * <p>
     * 人是靠这句话判断"该不该收这条候选"的，所以它必须说清**方向**：
     * "人删掉了 X"和"人补上了 X"派生出完全相反的断言。
     */
    public String summary() {
        List<String> parts = new ArrayList<>();
        if (!typesRemoved.isEmpty()) {
            parts.add("人删掉了 " + join(typesRemoved));
        }
        if (!typesAdded.isEmpty()) {
            parts.add("人补上了 " + join(typesAdded));
        }
        if (!seriesRemoved.isEmpty()) {
            parts.add("人的图表系列去掉了 " + join(seriesRemoved));
        }
        if (!seriesAdded.isEmpty()) {
            parts.add("人的图表系列加了 " + join(seriesAdded));
        }
        if (!apisRemoved.isEmpty()) {
            parts.add("人删掉了接口 " + join(apisRemoved));
        }
        if (!apisAdded.isEmpty()) {
            parts.add("人补了接口 " + join(apisAdded));
        }
        if (!dictsRemoved.isEmpty() || !dictsAdded.isEmpty()) {
            parts.add("字典有增删");
        }
        if (!varsRemoved.isEmpty() || !varsAdded.isEmpty()) {
            parts.add("变量有增删");
        }
        if (!dataSourcesRemoved.isEmpty() || !dataSourcesAdded.isEmpty()) {
            parts.add("数据源有增删");
        }
        if (!childPairsRemoved.isEmpty() || !childPairsAdded.isEmpty()) {
            parts.add("父子结构有调整");
        }
        if (columnDelta != 0) {
            parts.add("表格列数 " + signed(columnDelta));
        }
        if (dataCardDelta != 0) {
            parts.add("指标卡 " + signed(dataCardDelta));
        }
        if (chartGridDelta != 0) {
            parts.add("图表网格 " + signed(chartGridDelta));
        }
        return parts.isEmpty() ? "无结构改动" : String.join("；", parts);
    }

    private static String join(List<String> values) {
        int limit = Math.min(values.size(), 6);
        String joined = String.join("、", values.subList(0, limit));
        return values.size() > limit ? joined + " 等 " + values.size() + " 项" : joined;
    }

    private static String signed(int value) {
        return (value > 0 ? "+" : "") + value;
    }

    /** 序列化：落库到 {@code ai_gen_samples.diffJson} */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("typesRemoved", typesRemoved);
        map.put("typesAdded", typesAdded);
        map.put("seriesRemoved", seriesRemoved);
        map.put("seriesAdded", seriesAdded);
        map.put("apisRemoved", apisRemoved);
        map.put("apisAdded", apisAdded);
        map.put("dictsRemoved", dictsRemoved);
        map.put("dictsAdded", dictsAdded);
        map.put("varsRemoved", varsRemoved);
        map.put("varsAdded", varsAdded);
        map.put("dataSourcesRemoved", dataSourcesRemoved);
        map.put("dataSourcesAdded", dataSourcesAdded);
        map.put("childPairsRemoved", childPairsRemoved);
        map.put("childPairsAdded", childPairsAdded);
        map.put("columnDelta", columnDelta);
        map.put("dataCardDelta", dataCardDelta);
        map.put("chartGridDelta", chartGridDelta);
        map.put("magnitude", magnitude);
        // 摘要一起存：查询时不用再算一遍，且它读的是"当时"的事实，
        // 不会因为后续改了 SchemaDiff 的措辞而让历史记录的读法变化
        map.put("summary", summary());
        return map;
    }
}
