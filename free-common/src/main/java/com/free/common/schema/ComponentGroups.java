package com.free.common.schema;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 组件等价组：同一个能力可以由哪几个组件实现。
 * <p>
 * <b>它取代了 {@code capabilities} 那套「规则表 + 12 个动词」</b>，理由是同一个问题有更简单的解：
 * <ul>
 *   <li>旧方案：{@code ai_eval_capability_rules} 存 {@code {trend: {checks: [...]}}}，
 *       配一张「类型 → 能力」的映射表，再由 {@code CapabilityRuleEngine} 解释 12 个动词；</li>
 *   <li>新方案：一条断言 {@code requiredAnyTypes: [ChartPro, LineChart, BarChart, ...]}
 *       就表达了「要有图表」，不绑死组件名。</li>
 * </ul>
 * 旧方案实测 36 条 check 里 27 条与已有断言重复，且多维护一张表 + 一套引擎。
 *
 * <h3>为什么是代码常量而不是库表</h3>
 * 等价组是「平台有哪些组件能力」的事实，与组件契约同源，属于代码/知识域。
 * 散进业务库会让"改一个组件名要动数据"，而组件名恰恰是最常变的东西。
 *
 * <h3>只收「多实现」的组件</h3>
 * 单例组件（{@code PageContainer} / {@code Pagination} / {@code Tabs}）不进组：
 * 它们只有一种实现，"用等价组"只会让断言更松而没有收益。
 */
public final class ComponentGroups {

    /** 图表类：出现其中任意一个，就算"有图表" */
    public static final List<String> CHARTS = List.of(
            "ChartPro", "LineChart", "BarChart", "ColumnChart",
            "TinyLine", "TinyColumn", "PieChart");

    /** 表格类 */
    public static final List<String> TABLES = List.of("TablePro", "Table");

    /** 指标卡类 */
    public static final List<String> METRICS = List.of("DataCard", "MetricCard");

    /** 筛选表单类 */
    public static final List<String> FORMS = List.of("SearchForm", "FilterForm");

    /** 全部等价组，顺序固定（派生断言时按这个顺序产出，结果可复现） */
    public static final Map<String, List<String>> ALL = allGroups();

    private static Map<String, List<String>> allGroups() {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("charts", CHARTS);
        groups.put("tables", TABLES);
        groups.put("metrics", METRICS);
        groups.put("forms", FORMS);
        return Map.copyOf(groups);
    }

    /** 所有进过组的组件类型（用于判断"这个类型该不该单独要求"） */
    private static final Set<String> MEMBERS = members();

    private static Set<String> members() {
        Set<String> set = new LinkedHashSet<>();
        CHARTS.forEach(set::add);
        TABLES.forEach(set::add);
        METRICS.forEach(set::add);
        FORMS.forEach(set::add);
        return Set.copyOf(set);
    }

    private ComponentGroups() {
    }

    /**
     * 这个类型是否属于某个等价组。
     * <p>
     * 派生断言时用它分流：属于组 → 产 {@code requiredAnyTypes: [整组]}；
     * 不属于组 → 产 {@code requiredTypes: [它自己]}。
     */
    public static boolean isGrouped(String type) {
        return type != null && MEMBERS.contains(type);
    }

    /**
     * 从事实里找出「出现了哪几个组」。
     * <p>
     * 返回的 key 固定是 {@code ALL} 的顺序，value 是整组成员列表（不是"出现的那几个"）——
     * 断言要的是"要有图表"，不是"要有 ChartPro"。
     */
    public static Map<String, List<String>> groupsPresent(SchemaFacts facts) {
        Map<String, List<String>> present = new LinkedHashMap<>();
        if (facts == null) {
            return present;
        }
        Set<String> types = facts.types();
        ALL.forEach((name, members) -> {
            for (String member : members) {
                if (types.contains(member)) {
                    present.put(name, members);
                    return;
                }
            }
        });
        return present;
    }
}
