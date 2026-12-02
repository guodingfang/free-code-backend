package com.free.common.schema;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collection;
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
    /**
     * 只数 {@code TablePro} 的列数（取最大值）。
     * <p>
     * 与 {@link #columnCount} 并存是刻意的：{@link #columnCount} 是"任何带 columns 的组件"，
     * 更通用；而 minTableColumns/maxTableColumns 这两条历史断言的口径是**只有 TablePro**。
     * 迁移阶段先按历史口径对齐，否则交叉验证会出现无法解释的差异；
     * 要不要放宽到"任何表格类"是另一个决定，需要单独的提交与证据。
     */
    private int tableProColumnCount;
    private int dataComponents;
    private int boundDataComponents;
    private int selectWithOptions;
    /**
     * 宽松口径的下拉选项来源：{@code Select} 与 {@code Cascader}，且认静态 dataList。
     * <p>
     * 历史断言 minSelectOptions 只数 {@code Select} 且只认 apiId/dictType ——
     * 一个有静态 dataList 的下拉点开并不是空的，按那套口径却不算"有来源"。
     * 两个数都留着：交叉验证用历史口径，今后要改有据可依。
     */
    private int selectWithOptionsLoose;
    /** 只看 DataCard 的个数（历史 minDataCards/maxDataCards 的口径就是 DataCard，不含 MetricCard） */
    private int dataCardCount;
    /**
     * 页面声明过的接口地址（来自 {@code schema.apis[*].url}）。
     * <p>
     * 用于两条断言：{@code api:*} 问"这个接口被用了吗"、{@code forbidInventedApis}
     * 问"有没有页面自己编出来的接口"。后者要跟平台清单比，所以这里只如实收集。
     */
    private final Set<String> apiUrls = new LinkedHashSet<>();
    /** 页面引用到的数据源 code（来自元素的 {@code config.api.dataSourceCode}） */
    private final Set<String> dataSourceCodes = new LinkedHashSet<>();
    /** 页面引用到的字典类型（元素 {@code config.api.dictType} + {@code schema.dicts}） */
    private final Set<String> dictTypes = new LinkedHashSet<>();
    /** 页面声明/引用的变量 code（{@code schema.variables} + 插值 {@code {{ vars.x }}}） */
    private final Set<String> variableCodes = new LinkedHashSet<>();
    /** 只在 schema.variables 里声明过的变量（历史 var:* 断言的口径） */
    private final Set<String> declaredVariableCodes = new LinkedHashSet<>();
    /** 出现在 config.props / apis / variables 里的所有字符串值，供 {@code field:*} 做包含匹配 */
    private final List<String> strings = new ArrayList<>();
    /** 图表网格总数（ChartPro 的 {@code props.grids} 累加） */
    private int chartGrids;
    /** 样式键集合（元素 {@code config.style} 的字段名） */
    private final Set<String> styleKeys = new LinkedHashSet<>();

    /**
     * 平台已知接口的片段清单（由调用方从 free-page 资源清单注入）。
     * <p>
     * 不放进 {@link #of(JsonNode)} 是因为它**不属于页面**：判断"这个接口是不是编造的"
     * 必须拿平台侧的真实清单来比。空集合表示"没拿到清单"，此时相关断言判通过而不是判失败
     * —— 资源服务抖一下就让整批评测全红，比不查更麻烦。
     */
    private final List<String> knownApiSnippets = new ArrayList<>();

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
        facts.collectSchemaLevel(schema);
        return facts;
    }

    /**
     * 采集 schema 顶层的事实：接口地址、字典、变量。
     * <p>
     * 放在元素遍历之后，因为变量还要从元素插值里补（有些页面只在 props 里写
     * {@code {{ vars.x }}}，并没有在 {@code schema.variables} 里声明）。
     */
    private void collectSchemaLevel(JsonNode schema) {
        JsonNode apis = schema.get("apis");
        if (apis != null && apis.isObject()) {
            apis.fields().forEachRemaining(entry -> {
                JsonNode api = entry.getValue();
                String url = api == null ? null : api.path("url").asText(null);
                if (url != null && !url.isBlank()) {
                    apiUrls.add(url);
                }
                // 老版本把数据源 code 挂在 apis 上（两种写法都存在，都要认）
                if (api != null) {
                    String code = api.path("dataSourceCode").asText(null);
                    if (code != null && !code.isBlank()) {
                        dataSourceCodes.add(code);
                    }
                    // 还有第三种历史写法：apis[*].code 本身就是数据源编码
                    String apiCode = api.path("code").asText(null);
                    if (apiCode != null && !apiCode.isBlank()) {
                        dataSourceCodes.add(apiCode);
                    }
                }
            });
        }
        collectKeys(schema.get("dicts"), dictTypes, "dictType");
        collectKeys(schema.get("variables"), variableCodes, "name");
        // 历史口径只认"声明过的变量"；插值里出现的不算（见 declaredVariableCodes 的注释）
        declaredVariableCodes.addAll(variableCodes);
        collectStrings(schema.get("apis"));
        collectStrings(schema.get("variables"));
        // 变量插值：{{ vars.xxx }} —— 用正则扫一遍所有元素文本，比逐个 props 判断可靠
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\\{\\{\\s*vars\\.([A-Za-z_$][\\w$]*)")
                .matcher(String.valueOf(schema.get("elementsMap")));
        while (matcher.find()) {
            variableCodes.add(matcher.group(1));
        }
    }

    /** dicts / variables 既可能是对象也可能是数组，两种都收 */
    private static void collectKeys(JsonNode node, Set<String> target, String field) {
        if (node == null) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                String value = item.path(field).asText(null);
                if (value == null || value.isBlank()) {
                    value = item.path("code").asText(null);
                }
                if (value != null && !value.isBlank()) {
                    target.add(value);
                }
            }
        } else if (node.isObject()) {
            node.fieldNames().forEachRemaining(target::add);
        }
    }

    /** 递归收集所有字符串值，供 {@code field:*} 与 {@code style:*} 的包含匹配 */
    private void collectStrings(JsonNode node) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isTextual()) {
            strings.add(node.asText());
            return;
        }
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> collectStrings(entry.getValue()));
        } else if (node.isArray()) {
            node.forEach(this::collectStrings);
        }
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
                // 历史口径：只认 TablePro
                if ("TablePro".equals(type)) {
                    tableProColumnCount = Math.max(tableProColumnCount, columns.size());
                }
            }
            // 系列类型：ChartPro 用 grids[].series[]，其他图表用 series[]
            collectSeries(props.get("series"));
            JsonNode grids = props.get("grids");
            if (grids != null && grids.isArray()) {
                chartGrids += grids.size();
                for (JsonNode grid : grids) {
                    collectSeries(grid.get("series"));
                }
            }
        }
        // 元素级资源引用：数据源 / 字典（与 schema 顶层两种写法都要收）
        if (config != null && config.isObject()) {
            JsonNode api = config.get("api");
            if (api != null && api.isObject()) {
                addIfPresent(dataSourceCodes, api.path("dataSourceCode").asText(null));
                addIfPresent(dictTypes, api.path("dictType").asText(null));
            }
            JsonNode style = config.get("style");
            if (style != null && style.isObject()) {
                style.fieldNames().forEachRemaining(styleKeys::add);
            }
        }
        collectStrings(props);
        boolean bound = hasDataSource(element, config, props);
        // 下拉是否有选项来源：与"元素有没有绑数据"是两件事 ——
        // 这条断言问的是"筛选框点开是不是空的"，所以要单独数。
        if ("Select".equals(type) || "Cascader".equals(type)) {
            JsonNode propsForSelect = props;
            boolean hasStatic = propsForSelect != null && propsForSelect.isObject()
                    && propsForSelect.path("dataList").isArray()
                    && !propsForSelect.path("dataList").isEmpty();
            // 宽松口径（含 Cascader + 静态 dataList）
            if (bound || hasStatic) {
                selectWithOptionsLoose++;
            }
            // 历史口径：只认 Select，且只认 apiId / dictType（静态 dataList 不算）
            if ("Select".equals(type)) {
                JsonNode api = config == null ? null : config.get("api");
                boolean hasApi = api != null && api.isObject()
                        && !api.path("apiId").asText("").isBlank();
                boolean hasDict = api != null && api.isObject()
                        && !api.path("dictType").asText("").isBlank();
                if (hasApi || hasDict) {
                    selectWithOptions++;
                }
            }
        }
        if ("DataCard".equals(type)) {
            dataCardCount++;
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

    private static void addIfPresent(Set<String> target, String value) {
        if (value != null && !value.isBlank()) {
            target.add(value);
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

    /** 只数 TablePro 的列数（历史 minTableColumns / maxTableColumns 的口径） */
    public int tableProColumnCount() {
        return tableProColumnCount;
    }

    /** 历史口径的下拉选项来源：只认 Select + apiId/dictType */
    public int selectWithOptions() {
        return selectWithOptions;
    }

    /** 宽松口径：含 Cascader 与静态 dataList */
    public int selectWithOptionsLoose() {
        return selectWithOptionsLoose;
    }

    /** 只看 DataCard 的个数（不含 MetricCard），对应历史 minDataCards / maxDataCards */
    public int dataCardCount() {
        return dataCardCount;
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

    /** 页面声明过的接口地址（{@code schema.apis[*].url}） */
    public Set<String> apiUrls() {
        return apiUrls;
    }

    /** 页面引用到的数据源 code */
    public Set<String> dataSourceCodes() {
        return dataSourceCodes;
    }

    /** 页面引用到的字典类型 */
    public Set<String> dictTypes() {
        return dictTypes;
    }

    /** 页面声明或插值引用到的变量 code */
    public Set<String> variableCodes() {
        return variableCodes;
    }

    /**
     * 只在 {@code schema.variables} 里**声明过**的变量。
     * <p>
     * 历史断言 var:* 的口径就是这个（不认插值）。两者都留着：
     * 交叉验证用这个，改进版用 {@link #variableCodes()}。
     */
    public Set<String> declaredVariableCodes() {
        return declaredVariableCodes;
    }

    /** 图表网格总数（用于"一个图表里最多放几组"这类上限断言） */
    public int chartGrids() {
        return chartGrids;
    }

    public Set<String> styleKeys() {
        return styleKeys;
    }

    /**
     * 是否"出现过"某个字段名。
     * <p>
     * 用包含匹配而不是精确相等：字段可能出现在 {@code dataField}、{@code xField}、
     * 图表系列里的 {@code field}、表格列的 {@code field}……位置不固定，
     * 逐一枚举位置既容易漏，也会随组件演进失效。
     */
    public boolean mentionsField(String field) {
        if (field == null || field.isBlank()) {
            return false;
        }
        for (String value : strings) {
            if (value.contains(field)) {
                return true;
            }
        }
        return false;
    }

    /** 源码里是否出现某段文本（供 metrics 这类"在注释/警告里提到指标码"的断言用） */
    public boolean mentionsText(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        if (rawPayloadText.contains(text)) {
            return true;
        }
        return mentionsField(text);
    }

    /**
     * 整份生成结果（{@code done} 事件的 JSON 文本）。
     * <p>
     * {@code requiredMetrics} 这条断言问的是"提交给模型的 Plan 里有没有提到这些指标码"，
     * 而 Plan 不在 PageSchema 里，它只在生成结果的其他字段/注释/warnings 里出现。
     * 历史实现直接 {@code JSON.stringify(done)} 找子串，这里如实接收同一份文本，
     * 避免"在 Java 里猜它应该出现在哪"。
     */
    private String rawPayloadText = "";

    public void setRawPayloadText(String text) {
        this.rawPayloadText = text == null ? "" : text;
    }

    public void setKnownApiSnippets(java.util.Collection<String> snippets) {
        knownApiSnippets.clear();
        if (snippets != null) {
            for (String snippet : snippets) {
                if (snippet != null && !snippet.isBlank()) {
                    knownApiSnippets.add(snippet);
                }
            }
        }
    }

    public List<String> knownApiSnippets() {
        return knownApiSnippets;
    }

    // ---------------------------------------------------------------- 序列化

    /**
     * 序列化成 Map，用于落库（{@code ai_gen_samples.aiFactsJson}）。
     * <p>
     * <b>为什么存 facts 而不是整份 schema</b>：facts 约 300 字节，两份 schema 约 15KB。
     * 这张表要被批量扫描（{@code findTop2000}），存大字段会成为瓶颈。
     * <p>
     * <b>为什么只存派生字段，不存 {@code strings} / {@code rawPayloadText}</b>：
     * 那两项是给 {@code field:*} / {@code metrics} 这类**判定时**用的，
     * 捕获阶段不需要，且体积大（strings 可能是几 KB）。捕获只需要"结构长什么样"。
     */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("types", new ArrayList<>(types));
        map.put("typeCounts", new LinkedHashMap<>(typeCounts));
        map.put("childPairs", new ArrayList<>(childPairs));
        map.put("seriesTypes", new ArrayList<>(seriesTypes));
        map.put("apiUrls", new ArrayList<>(apiUrls));
        map.put("dataSourceCodes", new ArrayList<>(dataSourceCodes));
        map.put("dictTypes", new ArrayList<>(dictTypes));
        map.put("variableCodes", new ArrayList<>(variableCodes));
        map.put("declaredVariableCodes", new ArrayList<>(declaredVariableCodes));
        map.put("styleKeys", new ArrayList<>(styleKeys));
        map.put("columnCount", columnCount);
        map.put("tableProColumnCount", tableProColumnCount);
        map.put("dataComponents", dataComponents);
        map.put("boundDataComponents", boundDataComponents);
        map.put("selectWithOptions", selectWithOptions);
        map.put("selectWithOptionsLoose", selectWithOptionsLoose);
        map.put("dataCardCount", dataCardCount);
        map.put("chartGrids", chartGrids);
        return map;
    }

    /**
     * 从 {@link #toMap()} 的产物还原。
     * <p>
     * 只还原"结构"部分；{@code strings} / {@code rawPayloadText} / {@code knownApiSnippets}
     * 不进序列化，所以还原出来的对象**不能用于 {@code field:*} / {@code metrics} 判定**。
     * 它的用途只有一个：跟另一份 facts 做差分（{@code SchemaDiff}），
     * 以及从最终版派生断言 —— 两者都只依赖结构。
     */
    @SuppressWarnings("unchecked")
    public static SchemaFacts fromMap(Map<String, Object> map) {
        SchemaFacts facts = new SchemaFacts();
        if (map == null || map.isEmpty()) {
            return facts;
        }
        facts.types.addAll(strings(map.get("types")));
        Object counts = map.get("typeCounts");
        if (counts instanceof Map<?, ?> raw) {
            raw.forEach((key, value) -> {
                if (key != null && value instanceof Number number) {
                    facts.typeCounts.put(String.valueOf(key), number.intValue());
                }
            });
        }
        facts.childPairs.addAll(strings(map.get("childPairs")));
        facts.seriesTypes.addAll(strings(map.get("seriesTypes")));
        facts.apiUrls.addAll(strings(map.get("apiUrls")));
        facts.dataSourceCodes.addAll(strings(map.get("dataSourceCodes")));
        facts.dictTypes.addAll(strings(map.get("dictTypes")));
        facts.variableCodes.addAll(strings(map.get("variableCodes")));
        facts.declaredVariableCodes.addAll(strings(map.get("declaredVariableCodes")));
        facts.styleKeys.addAll(strings(map.get("styleKeys")));
        facts.columnCount = intOf(map.get("columnCount"));
        facts.tableProColumnCount = intOf(map.get("tableProColumnCount"));
        facts.dataComponents = intOf(map.get("dataComponents"));
        facts.boundDataComponents = intOf(map.get("boundDataComponents"));
        facts.selectWithOptions = intOf(map.get("selectWithOptions"));
        facts.selectWithOptionsLoose = intOf(map.get("selectWithOptionsLoose"));
        facts.dataCardCount = intOf(map.get("dataCardCount"));
        facts.chartGrids = intOf(map.get("chartGrids"));
        return facts;
    }

    private static List<String> strings(Object raw) {
        List<String> result = new ArrayList<>();
        if (raw instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    result.add(String.valueOf(item));
                }
            }
        }
        return result;
    }

    private static int intOf(Object raw) {
        return raw instanceof Number number ? number.intValue() : 0;
    }
}
