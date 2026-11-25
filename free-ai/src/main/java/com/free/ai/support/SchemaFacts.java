package com.free.ai.support;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 从 PageSchema 里抽取「可被断言的事实」。
 * <p>
 * 为什么要抽这一层：能力规则（{@code ai_eval_capability_rules}）只描述
 * 「这条需求应该具备哪些结构特征」，不关心从哪里取数。
 * 抽成事实之后，同一份规则既能用于**真实评测**（对刚生成的 schema），
 * 也能用于**规则试跑**（对历史基线里的 schema，零 token 秒级返回）。
 * <p>
 * 这里刻意**不认识任何具体资源名**（接口地址、字典码、字段名都不出现）：
 * 资源是业务数据，随时会变；一旦判据依赖具体资源名，它就会比资源先过期。
 */
public final class SchemaFacts {

    private final Set<String> types = new LinkedHashSet<>();
    /**
     * 类型 → **元素个数**。
     * <p>
     * 与 {@link #types} 的区别是刻意的：{@code hasType} 问"有没有"，用 Set 就够；
     * 但 {@code minTypeCount: DataCard >= 2} 问"有几个"，用 Set 会把两张指标卡算成一张，
     * 断言永远不过。这个坑一开始就踩了，所以计数单独存。
     */
    private final Map<String, Integer> typeCounts = new LinkedHashMap<>();
    private final Set<String> childPairs = new LinkedHashSet<>();
    private final Set<String> seriesTypes = new LinkedHashSet<>();
    /** 每个元素的 (类型, 是否有数据来源)；markDataComponents 时才知道哪些类型算"数据组件" */
    private final List<ElementBound> elements = new ArrayList<>();
    private int columnCount;
    private int dataComponents;
    private int boundDataComponents;
    private int selectWithOptions;

    /** 元素类型 + 它自己有没有绑到数据来源 */
    private record ElementBound(String type, boolean bound) {
    }

    private SchemaFacts() {
    }

    /**
     * 解析一份 PageSchema。
     * <p>
     * 元素来源以 {@code elementsMap} 为准，缺失时回落 {@code elements}：
     * 前者是编辑器实际渲染用的（含 parentId），后者在历史产物里可能被裁掉。
     */
    public static SchemaFacts of(JsonNode schema) {
        SchemaFacts facts = new SchemaFacts();
        if (schema == null || !schema.isObject()) {
            return facts;
        }
        // 父子关系要两遍：先收全 id→type，再算 type>childType。
        // 所以这里不能边遍历边算，先落到临时 map。
        Map<String, String> typeOf = new LinkedHashMap<>();
        Map<String, String> parentOf = new LinkedHashMap<>();
        JsonNode map = schema.get("elementsMap");
        if (map != null && map.isObject()) {
            map.fields().forEachRemaining(entry ->
                    facts.visit(entry.getValue(), typeOf, parentOf));
        } else {
            JsonNode array = schema.get("elements");
            if (array != null && array.isArray()) {
                array.forEach(item -> facts.visit(item, typeOf, parentOf));
            }
        }
        parentOf.forEach((childId, parentId) -> {
            String parentType = typeOf.get(parentId);
            String childType = typeOf.get(childId);
            if (parentType != null && childType != null) {
                facts.childPairs.add(parentType + ">" + childType);
            }
        });
        return facts;
    }

    private void visit(JsonNode element, Map<String, String> typeOf, Map<String, String> parentOf) {
        if (element == null || !element.isObject()) {
            return;
        }
        String id = element.path("id").asText(null);
        String type = element.path("type").asText(null);
        if (type != null && !type.isBlank()) {
            types.add(type);
            typeCounts.merge(type, 1, Integer::sum);
        }
        if (id != null && !id.isBlank() && type != null) {
            typeOf.put(id, type);
            String parentId = element.path("parentId").asText(null);
            if (parentId != null && !parentId.isBlank()) {
                parentOf.put(id, parentId);
            }
        }
        JsonNode config = element.get("config");
        JsonNode props = config == null ? null : config.get("props");
        if (props != null && props.isObject()) {
            // 列数：表格类组件的 columns 长度（取所有表格元素的最大值，
            // 因为"至少要 X 列"的语义是"有一张够宽的明细表"，不是"每张都够宽"）
            JsonNode columns = props.get("columns");
            if (columns != null && columns.isArray()) {
                columnCount = Math.max(columnCount, columns.size());
            }
            // 系列类型：ChartPro 用 grids[].series[]，其他图表用 series[]
            collectSeries(props.get("series"));
            JsonNode grids = props.get("grids");
            if (grids != null && grids.isArray()) {
                for (JsonNode grid : grids) {
                    collectSeries(grid.get("series"));
                }
            }
        }
        boolean bound = hasDataSource(element, config, props);
        // 下拉是否有选项来源：与"元素有没有绑数据"是两件事 ——
        // 这条断言问的是"筛选框点开是不是空的"，所以要单独数 Select / Cascader。
        if ("Select".equals(type) || "Cascader".equals(type)) {
            JsonNode propsForSelect = props;
            boolean hasStatic = propsForSelect != null && propsForSelect.isObject()
                    && propsForSelect.path("dataList").isArray()
                    && !propsForSelect.path("dataList").isEmpty();
            if (bound || hasStatic) {
                selectWithOptions++;
            }
        }
        if (type != null) {
            elements.add(new ElementBound(type, bound));
        }
    }

    /**
     * 这个元素自己有没有数据来源。
     * <p>
     * 四种都算：接口（{@code api.apiId}）/ 字典（{@code api.dictType}）/
     * 静态列表（{@code props.dataList}）/ 变量插值（{@code {{ vars.x }}}）。
     * **不关心具体是哪个接口或字典**——资源名不进判据。
     * <p>
     * 早期版本只统计了 Select 的选项来源，`boundDataComponents` 从未被赋值，
     * 于是 {@code hasBinding} 断言恒判失败（0/x）。那种"代码在但不工作"比没有更糟。
     */
    private static boolean hasDataSource(JsonNode element, JsonNode config, JsonNode props) {
        JsonNode api = config == null ? null : config.get("api");
        if (api != null && api.isObject()) {
            if (!api.path("apiId").asText("").isBlank()) {
                return true;
            }
            if (!api.path("dictType").asText("").isBlank()) {
                return true;
            }
            if (!api.path("dataSourceCode").asText("").isBlank()) {
                return true;
            }
        }
        if (props != null && props.isObject()) {
            JsonNode dataList = props.get("dataList");
            if (dataList != null && dataList.isArray() && !dataList.isEmpty()) {
                return true;
            }
        }
        // 变量插值：任意 props 字符串里出现 {{ vars.
        return element.toString().contains("{{ vars.");
    }

    private void collectSeries(JsonNode series) {
        if (series == null || !series.isArray()) {
            return;
        }
        for (JsonNode item : series) {
            String type = item.path("type").asText(null);
            if (type != null && !type.isBlank()) {
                seriesTypes.add(type);
            }
        }
    }

    public Set<String> types() {
        return types;
    }

    /** 某类型出现了几次（元素个数，不是去重后的类型数） */
    public int countOfType(String type) {
        return typeCounts.getOrDefault(type, 0);
    }

    /** 命中的**元素总数**（多个类型合并计数） */
    public int countOfTypes(Set<String> targets) {
        int total = 0;
        for (String type : targets) {
            total += countOfType(type);
        }
        return total;
    }

    public Set<String> childPairs() {
        return childPairs;
    }

    public Set<String> seriesTypes() {
        return seriesTypes;
    }

    public int columnCount() {
        return columnCount;
    }

    public int selectWithOptions() {
        return selectWithOptions;
    }

    /**
     * 按判据给出的「数据组件类型」统计两个数：
     * 有多少个数据组件、其中有多少个真的绑到了数据来源。
     * <p>
     * 用"每个元素自己有没有来源"而不是"页面上有没有任何来源"：
     * 有三张指标卡、只给一张绑了接口，另一半仍是空壳，不能算通过。
     */
    public void markDataComponents(Set<String> dataComponentTypes) {
        if (dataComponentTypes == null) {
            return;
        }
        dataComponents = 0;
        boundDataComponents = 0;
        for (ElementBound element : elements) {
            if (!dataComponentTypes.contains(element.type())) {
                continue;
            }
            dataComponents++;
            if (element.bound()) {
                boundDataComponents++;
            }
        }
    }

    public int dataComponents() {
        return dataComponents;
    }

    /** 数据组件里"自己绑到了来源"的个数；未调用 {@link #markDataComponents} 时为 0 */
    public int boundDataComponents() {
        return boundDataComponents;
    }
}
