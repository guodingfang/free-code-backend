package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 生成结果的数据映射补齐器。
 * <p>
 * 模型经常能生成 API / 变量，但漏掉 DataCard.dataList、ChartPro.grids、TablePro.columns，
 * 或把字段名写错（持仓电费 -> ce）。这里按参考页面的“标题 → 字段”做确定性补齐：
 * 只补缺失/明显错误的绑定字段，不覆盖用户已有布局与文案。
 */
@Component
public class BindingNormalizer {

    public List<String> apply(JsonNode schema, JsonNode referencePages) {
        if (schema == null || !schema.isObject() || referencePages == null || !referencePages.isArray()) {
            return List.of();
        }
        JsonNode elementsMap = schema.get("elementsMap");
        if (elementsMap == null || !elementsMap.isObject()) {
            return List.of();
        }
        Map<String, List<ObjectNode>> refs = referenceProps(referencePages);
        Map<String, List<ObjectNode>> refElements = referenceElements(referencePages);
        Map<String, ObjectNode> refById = referenceById(referencePages);
        List<String> warnings = new ArrayList<>();
        normalizeReferenceApis(schema, referencePages, warnings);
        int cards = 0;
        int charts = 0;
        int tables = 0;
        int filters = 0;
        Map<String, Integer> cardCursor = new LinkedHashMap<>();
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (!(entry.getValue() instanceof ObjectNode element)) {
                continue;
            }
            ObjectNode config = object(element, "config");
            ObjectNode props = object(config, "props");
            String apiId = text(config.path("api"), "apiId");
            String type = text(element, "type");
            if (isDataComponent(type)) {
                ObjectNode ref = dataRef(refs, refById, type, text(element, "id"), cardCursor);
                boolean changed = false;
                if ("DataCard".equals(type)) {
                    changed = ref != null && normalizeCard(props, ref, text(element, "id"));
                    cards += changed ? 1 : 0;
                } else if ("ChartPro".equals(type) || "Chart".equals(type)) {
                    changed = ref != null && normalizeChart(props, ref, text(element, "id"));
                    charts += changed ? 1 : 0;
                } else {
                    changed = ref != null && normalizeTable(props, ref);
                    tables += changed ? 1 : 0;
                }
                if ("TablePro".equals(type) || "Table".equals(type)) {
                    changed |= capTableColumns(props);
                }
                // 图表/表格必须有 API 才可能取数；模型漏写时按接口 URL/名称推断
                if (!StringUtils.hasText(apiId)
                        && ("ChartPro".equals(type) || "Chart".equals(type)
                        || "TablePro".equals(type) || "Table".equals(type))) {
                    String inferred = inferApiId(schema, type);
                    if (StringUtils.hasText(inferred)) {
                        object(config, "api").put("apiId", inferred);
                        changed = true;
                    }
                }
                continue;
            }
            if (!StringUtils.hasText(apiId) && ("Select".equals(type) || "Cascader".equals(type)
                    || "DatePickerRange".equals(type))) {
                ObjectNode ref = pickFilter(refElements.getOrDefault(type, List.of()), props);
                if (ref != null && normalizeFilter(config, props, ref)) {
                    filters++;
                }
                continue;
            }
            if (!StringUtils.hasText(apiId)) {
                continue;
            }
        }
        if (cards + charts + tables + filters > 0) {
            warnings.add("已从参考页面补齐数据映射：指标卡 " + cards + " 个、图表 " + charts
                    + " 个、表格 " + tables + " 个、筛选 " + filters + " 个；请复核字段口径");
        }
        return warnings;
    }

    private void normalizeReferenceApis(JsonNode schema, JsonNode referencePages,
                                        List<String> warnings) {
        JsonNode apis = schema.get("apis");
        if (apis == null || !apis.isObject()) {
            return;
        }
        Map<String, JsonNode> refByUrl = new LinkedHashMap<>();
        Map<String, JsonNode> refFilters = new LinkedHashMap<>();
        for (JsonNode page : referencePages) {
            JsonNode refApis = page.get("apis");
            if (refApis != null && refApis.isArray()) {
                for (JsonNode api : refApis) {
                    String code = text(api, "dataSourceCode");
                    String url = text(api, "url");
                    if (StringUtils.hasText(code) && StringUtils.hasText(url)) {
                        refByUrl.putIfAbsent(normalizeUrl(url), api);
                    }
                }
            }
            JsonNode elements = page.get("elements");
            if (elements != null && elements.isArray()) {
                for (JsonNode element : elements) {
                    String type = text(element, "type");
                    if (!"Select".equals(type) && !"Cascader".equals(type)
                            && !"DatePickerRange".equals(type)) {
                        continue;
                    }
                    String name = text(element.path("props").path("formItem"), "name");
                    if (StringUtils.hasText(name) && element.get("api") instanceof ObjectNode) {
                        refFilters.putIfAbsent(type + "|" + name, element);
                    }
                }
            }
        }

        int normalized = 0;
        var apiFields = apis.fields();
        while (apiFields.hasNext()) {
            var entry = apiFields.next();
            if (!(entry.getValue() instanceof ObjectNode api)) {
                continue;
            }
            if ("dataSource".equals(text(api, "sourceType"))) {
                api.put("sourceType", "api");
            }
            String url = text(api, "url");
            if (!StringUtils.hasText(url)) {
                continue;
            }
            JsonNode ref = refByUrl.get(normalizeUrl(url));
            if (ref == null) {
                continue;
            }
            String code = text(ref, "dataSourceCode");
            if (!StringUtils.hasText(code)) {
                continue;
            }
            api.put("sourceType", "api");
            api.put("dataSourceCode", code);
            ObjectNode source = object(api, "source");
            source.put("mode", "reference");
            String moduleId = text(schema, "moduleId");
            if (StringUtils.hasText(moduleId)) {
                source.put("moduleId", moduleId);
            }
            normalized++;
        }
        if (normalized > 0) {
            warnings.add("已把 " + normalized + " 个内联接口归一为平台数据源引用");
        }

        int transformed = 0;
        JsonNode elementsMap = schema.get("elementsMap");
        if (elementsMap != null && elementsMap.isObject()) {
            var elements = elementsMap.fields();
            while (elements.hasNext()) {
                var entry = elements.next();
                if (!(entry.getValue() instanceof ObjectNode element)) {
                    continue;
                }
                String type = text(element, "type");
                if (!"Select".equals(type) && !"Cascader".equals(type)
                        && !"DatePickerRange".equals(type)) {
                    continue;
                }
                ObjectNode config = object(element, "config");
                JsonNode apiConfig = config.get("api");
                if (!(apiConfig instanceof ObjectNode) || !StringUtils.hasText(text(apiConfig, "apiId"))) {
                    continue;
                }
                String name = text(config.path("props").path("formItem"), "name");
                JsonNode ref = refFilters.get(type + "|" + name);
                if (ref == null || !(ref.get("api") instanceof ObjectNode refApi)) {
                    continue;
                }
                ObjectNode target = object(config, "api");
                JsonNode transforms = refApi.get("transforms");
                if (transforms != null && !transforms.isNull()
                        && (!target.hasNonNull("transforms") || target.get("transforms").isEmpty())) {
                    target.set("transforms", transforms.deepCopy());
                    transformed++;
                }
                copyIfMissing(target, refApi, "sourceField");
                copyIfMissing(target, refApi, "dictType");
            }
        }
        if (transformed > 0) {
            warnings.add("已从参考页面补齐 " + transformed + " 个筛选器的 transforms");
        }
    }

    private String normalizeUrl(String url) {
        if (url == null) {
            return "";
        }
        int query = url.indexOf('?');
        return query < 0 ? url.trim() : url.substring(0, query).trim();
    }

    private boolean isDataComponent(String type) {
        return "DataCard".equals(type) || "ChartPro".equals(type) || "Chart".equals(type)
                || "TablePro".equals(type) || "Table".equals(type);
    }

    private ObjectNode dataRef(Map<String, List<ObjectNode>> refs, Map<String, ObjectNode> refById,
                               String type, String elementId, Map<String, Integer> cursor) {
        if (StringUtils.hasText(elementId) && refById.containsKey(elementId)) {
            return refById.get(elementId);
        }
        if ("DataCard".equals(type)) {
            List<ObjectNode> list = refs.getOrDefault("DataCard", List.of());
            return pick(list, cursor.merge("DataCard", 1, Integer::sum) - 1);
        }
        if ("ChartPro".equals(type) || "Chart".equals(type)) {
            return pick(refs.getOrDefault(type, refs.getOrDefault("ChartPro", List.of())), 0);
        }
        return pick(refs.getOrDefault(type, refs.getOrDefault("TablePro", List.of())), 0);
    }

    private String inferApiId(JsonNode schema, String type) {
        JsonNode apis = schema.get("apis");
        if (apis == null || !apis.isObject()) {
            return null;
        }
        String fallback = null;
        var fields = apis.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            JsonNode api = entry.getValue();
            String url = text(api, "url");
            String name = text(api, "name");
            if (!StringUtils.hasText(url)) {
                continue;
            }
            if (fallback == null) {
                fallback = entry.getKey();
            }
            String lowerUrl = url.toLowerCase(Locale.ROOT);
            if ("DataCard".equals(type)
                    && (lowerUrl.endsWith("/sum") || (name != null && name.contains("总览")))) {
                return entry.getKey();
            }
            if (("ChartPro".equals(type) || "Chart".equals(type))
                    && (lowerUrl.contains("analysis") || (name != null
                    && (name.contains("图表") || name.contains("趋势"))))) {
                return entry.getKey();
            }
            if (("TablePro".equals(type) || "Table".equals(type))
                    && (lowerUrl.contains("details") || (name != null
                    && (name.contains("明细") || name.contains("表格"))))) {
                return entry.getKey();
            }
        }
        return fallback;
    }

    private boolean normalizeFilter(ObjectNode config, ObjectNode props, ObjectNode ref) {
        boolean changed = false;
        JsonNode refApi = ref.get("api");
        if (refApi instanceof ObjectNode && !StringUtils.hasText(text(config.path("api"), "apiId"))) {
            config.set("api", refApi.deepCopy());
            changed = true;
        }
        JsonNode refProps = ref.get("props");
        if (refProps instanceof ObjectNode refPropNode) {
            for (String key : List.of("formItem", "placeholder", "multiple")) {
                if (!props.has(key)) {
                    JsonNode value = refPropNode.get(key);
                    if (value != null && !value.isNull()) {
                        props.set(key, value.deepCopy());
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    private ObjectNode pickFilter(List<ObjectNode> list, ObjectNode props) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        String name = text(props.path("formItem"), "name");
        String label = text(props.path("formItem"), "label");
        String placeholder = text(props, "placeholder");
        for (ObjectNode ref : list) {
            String refName = text(ref.path("props").path("formItem"), "name");
            if (StringUtils.hasText(name) && name.equals(refName)) {
                return ref;
            }
            String refLabel = text(ref.path("props").path("formItem"), "label");
            if (StringUtils.hasText(label) && label.equals(refLabel)) {
                return ref;
            }
            String refPlaceholder = text(ref.path("props"), "placeholder");
            if (StringUtils.hasText(placeholder) && placeholder.equals(refPlaceholder)) {
                return ref;
            }
        }
        return list.get(0);
    }

    private boolean normalizeCard(ObjectNode props, ObjectNode ref, String elementId) {
        JsonNode refList = ref.get("dataList");
        ArrayNode current = array(props, "dataList");
        boolean changed = false;
        if (refList != null && refList.isArray() && !refList.isEmpty()) {
            if (current.isEmpty()) {
                String token = cardToken(elementId);
                JsonNode matched = findByLabelToken(refList, token);
                if (matched != null) {
                    current.add(matched.deepCopy());
                } else {
                    props.set("dataList", refList.deepCopy());
                }
                copyIfMissing(props, ref, "labelField");
                copyIfMissing(props, ref, "valueField");
                copyIfMissing(props, ref, "emptyText");
                return true;
            }
            for (JsonNode item : current) {
                if (!(item instanceof ObjectNode card)) {
                    continue;
                }
                String label = text(card, "label");
                JsonNode matched = findByLabel(refList, label);
                if (matched != null && matched.hasNonNull("value")) {
                    card.set("value", matched.get("value").deepCopy());
                    changed = true;
                }
            }
            // “指标卡”场景：一个卡片只保留一个主指标，避免把参考页的“差值”也塞进来
            String token = cardToken(elementId);
            if (StringUtils.hasText(token) && current.size() > 1) {
                JsonNode preferred = findByLabelTokenWithoutDiff(current, token);
                if (preferred != null) {
                    props.putArray("dataList").add(preferred.deepCopy());
                    changed = true;
                }
            }
        }
        if (!hasText(props, "dataField") && !hasNonEmptyArray(props, "dataList")) {
            for (String key : List.of("dataField", "labelField", "valueField", "emptyText")) {
                copyIfMissing(props, ref, key);
            }
            changed = true;
        }
        return changed;
    }

    private String cardToken(String elementId) {
        if (!StringUtils.hasText(elementId)) {
            return null;
        }
        String id = elementId.toLowerCase(Locale.ROOT);
        if (id.contains("fee") || id.contains("电费")) {
            return "电费";
        }
        if (id.contains("price") || id.contains("avg") || id.contains("均价")) {
            return "均价";
        }
        if (id.contains("qty") || id.contains("quantity") || id.contains("energy")
                || id.contains("电量")) {
            return "电量";
        }
        return null;
    }

    private boolean normalizeChart(ObjectNode props, ObjectNode ref, String elementId) {
        boolean changed = false;
        if (!hasNonEmptyArray(props, "grids") && !hasNonEmptyArray(props, "series")
                && !hasText(props, "dataField")) {
            boolean filled = copyMinimalChart(props, ref);
            normalizeSeriesTypesInGrids(props);
            return filled;
        }
        normalizeSeriesTypes(props.get("series"));
        JsonNode grids = props.get("grids");
        if (grids != null && grids.isArray()) {
            for (JsonNode grid : grids) {
                if (grid.isObject()) {
                    normalizeSeriesTypes(grid.get("series"));
                }
            }
        }
        Map<String, String> fieldByName = chartFields(ref);
        if (!fieldByName.isEmpty()) {
            changed |= mapSeries(props.get("series"), fieldByName);
            if (grids != null && grids.isArray()) {
                for (JsonNode grid : grids) {
                    if (grid.isObject()) {
                        changed |= mapSeries(grid.get("series"), fieldByName);
                    }
                }
            }
        }
        changed |= trimChartSeries(props);
        changed |= ensureReferenceSeries(props, ref);
        return changed;
    }

    /**
     * 参考图有柱+线、生成图只有一个系列时，从参考图补缺失的那一条。
     * 只处理单系列图，避免给用户明确只要柱状图的页面额外加线。
     */
    private boolean ensureReferenceSeries(ObjectNode props, ObjectNode ref) {
        JsonNode refSeries = firstSeries(ref);
        if (refSeries == null || !refSeries.isArray()) {
            return false;
        }
        JsonNode refBar = null;
        JsonNode refLine = null;
        for (JsonNode item : refSeries) {
            String type = text(item, "type");
            if (refBar == null && ("bar".equals(type) || "column".equals(type))) {
                refBar = item;
            } else if (refLine == null && "line".equals(type)) {
                refLine = item;
            }
        }
        if (refBar == null || refLine == null) {
            return false;
        }
        ArrayNode target = targetSeries(props);
        if (target == null || target.isEmpty() || target.size() > 1) {
            return false;
        }
        String type = text(target.get(0), "type");
        if ("bar".equals(type) || "column".equals(type)) {
            target.add(refLine.deepCopy());
            return true;
        }
        if ("line".equals(type)) {
            target.add(refBar.deepCopy());
            return true;
        }
        return false;
    }

    private JsonNode firstSeries(ObjectNode props) {
        JsonNode grids = props.get("grids");
        if (grids != null && grids.isArray() && !grids.isEmpty()
                && grids.get(0).isObject() && grids.get(0).get("series") != null) {
            return grids.get(0).get("series");
        }
        JsonNode series = props.get("series");
        return series != null && series.isArray() ? series : null;
    }

    private ArrayNode targetSeries(ObjectNode props) {
        JsonNode grids = props.get("grids");
        if (grids != null && grids.isArray() && !grids.isEmpty()
                && grids.get(0) instanceof ObjectNode grid
                && grid.get("series") instanceof ArrayNode series) {
            return series;
        }
        JsonNode series = props.get("series");
        return series instanceof ArrayNode array ? array : null;
    }

    /**
     * 生成页默认只保留一个 grid、一个柱 + 一条线，避免把参考页的多组分析图全搬过来。
     */
    private void normalizeSeriesTypesInGrids(ObjectNode props) {
        normalizeSeriesTypes(props.get("series"));
        JsonNode grids = props.get("grids");
        if (grids != null && grids.isArray()) {
            for (JsonNode grid : grids) {
                if (grid.isObject()) {
                    normalizeSeriesTypes(grid.get("series"));
                }
            }
        }
    }

    private void normalizeSeriesTypes(JsonNode series) {
        if (series == null || !series.isArray()) {
            return;
        }
        for (JsonNode item : series) {
            if (item instanceof ObjectNode node && "column".equals(text(node, "type"))) {
                node.put("type", "bar");
            }
        }
    }

    private boolean trimChartSeries(ObjectNode props) {        JsonNode grids = props.get("grids");
        if (grids == null || !grids.isArray() || grids.isEmpty()) {
            return false;
        }
        boolean changed = false;
        if (grids.size() > 1) {
            ObjectNode first = ((ObjectNode) grids.get(0)).deepCopy();
            props.putArray("grids").add(first);
            grids = props.get("grids");
            changed = true;
        }
        for (JsonNode grid : grids) {
            if (!(grid instanceof ObjectNode gridNode)) {
                continue;
            }
            JsonNode series = gridNode.get("series");
            if (series == null || !series.isArray() || series.size() <= 2) {
                continue;
            }
            JsonNode bar = null;
            JsonNode line = null;
            for (JsonNode item : series) {
                String type = text(item, "type");
                if (bar == null && ("bar".equals(type) || "column".equals(type))) {
                    bar = item;
                } else if (line == null && "line".equals(type)) {
                    line = item;
                }
            }
            if (bar != null || line != null) {
                ArrayNode kept = gridNode.putArray("series");
                if (bar != null) {
                    kept.add(bar.deepCopy());
                }
                if (line != null) {
                    kept.add(line.deepCopy());
                }
                changed = true;
            }
        }
        return changed;
    }

    /**
     * 空图表默认只取“一个柱 + 一条线”，避免把参考页面的全部 series 都搬过来。
     */
    private boolean copyMinimalChart(ObjectNode props, ObjectNode ref) {
        for (String key : List.of("xField", "dataField", "yAxis")) {
            copyIfMissing(props, ref, key);
        }
        JsonNode refGrids = ref.get("grids");
        if (refGrids != null && refGrids.isArray() && !refGrids.isEmpty()) {
            JsonNode refGrid = refGrids.get(0);
            ObjectNode grid = refGrid.deepCopy();
            JsonNode series = refGrid.get("series");
            JsonNode bar = null;
            JsonNode line = null;
            if (series != null && series.isArray()) {
                for (JsonNode item : series) {
                    String type = text(item, "type");
                    if (bar == null && ("bar".equals(type) || "column".equals(type))) {
                        bar = item;
                    } else if (line == null && "line".equals(type)) {
                        line = item;
                    }
                }
            }
            if (bar != null || line != null) {
                ArrayNode chosen = grid.putArray("series");
                if (bar != null) {
                    chosen.add(bar.deepCopy());
                }
                if (line != null) {
                    chosen.add(line.deepCopy());
                }
            }
            props.putArray("grids").add(grid);
            return true;
        }
        if (ref.get("series") != null) {
            props.set("series", ref.get("series").deepCopy());
            return true;
        }
        return false;
    }

    private boolean normalizeTable(ObjectNode props, ObjectNode ref) {
        JsonNode refColumns = ref.get("columns");
        ArrayNode current = array(props, "columns");
        if (refColumns == null || !refColumns.isArray() || refColumns.isEmpty()) {
            return false;
        }
        if (current.isEmpty()) {
            props.set("columns", refColumns.deepCopy());
            copyIfMissing(props, ref, "dataField");
            copyIfMissing(props, ref, "rowKey");
            return true;
        }
        boolean changed = false;
        for (JsonNode item : current) {
            if (!(item instanceof ObjectNode column)) {
                continue;
            }
            String title = text(column, "title");
            JsonNode matched = findByTitle(refColumns, title);
            if (matched != null && matched.hasNonNull("field")) {
                column.set("field", matched.get("field").deepCopy());
                changed = true;
            }
        }
        if (!hasText(props, "dataField")) {
            copyIfMissing(props, ref, "dataField");
            changed = true;
        }
        changed |= capTableColumns(props);
        return changed;
    }

    private boolean capTableColumns(ObjectNode props) {
        JsonNode columns = props.get("columns");
        if (columns == null || !columns.isArray() || columns.size() <= 8) {
            return false;
        }
        ArrayNode kept = props.putArray("columns");
        for (int i = 0; i < 8; i++) {
            kept.add(columns.get(i).deepCopy());
        }
        return true;
    }

    // ---------------------------------------------------------------- 工具

    private Map<String, ObjectNode> referenceById(JsonNode referencePages) {
        Map<String, ObjectNode> result = new LinkedHashMap<>();
        for (JsonNode page : referencePages) {
            JsonNode elements = page.get("elements");
            if (elements == null || !elements.isArray()) {
                continue;
            }
            for (JsonNode element : elements) {
                if (!(element instanceof ObjectNode node)) {
                    continue;
                }
                String id = text(node, "id");
                if (StringUtils.hasText(id) && node.get("props") instanceof ObjectNode) {
                    result.putIfAbsent(id, node);
                }
            }
        }
        return result;
    }

    private Map<String, List<ObjectNode>> referenceElements(JsonNode referencePages) {
        Map<String, List<ObjectNode>> result = new LinkedHashMap<>();
        for (JsonNode page : referencePages) {
            JsonNode elements = page.get("elements");
            if (elements == null || !elements.isArray()) {
                continue;
            }
            for (JsonNode element : elements) {
                if (!(element instanceof ObjectNode node)) {
                    continue;
                }
                String type = text(node, "type");
                if (StringUtils.hasText(type)) {
                    result.computeIfAbsent(type, k -> new ArrayList<>()).add(node);
                }
            }
        }
        return result;
    }

    private Map<String, List<ObjectNode>> referenceProps(JsonNode referencePages) {
        Map<String, List<ObjectNode>> result = new LinkedHashMap<>();
        for (JsonNode page : referencePages) {
            JsonNode elements = page.get("elements");
            if (elements == null || !elements.isArray()) {
                continue;
            }
            for (JsonNode element : elements) {
                if (!(element instanceof ObjectNode node)) {
                    continue;
                }
                String type = text(node, "type");
                JsonNode props = node.get("props");
                if (StringUtils.hasText(type) && props instanceof ObjectNode propNode) {
                    result.computeIfAbsent(type, k -> new ArrayList<>()).add(propNode);
                }
            }
        }
        return result;
    }

    private ObjectNode pick(List<ObjectNode> list, int index) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        return list.get(Math.min(Math.max(index, 0), list.size() - 1));
    }

    private Map<String, String> chartFields(ObjectNode ref) {
        Map<String, String> result = new LinkedHashMap<>();
        collectSeries(ref.get("series"), result);
        JsonNode grids = ref.get("grids");
        if (grids != null && grids.isArray()) {
            for (JsonNode grid : grids) {
                if (grid.isObject()) {
                    collectSeries(grid.get("series"), result);
                }
            }
        }
        return result;
    }

    private void collectSeries(JsonNode series, Map<String, String> result) {
        if (series == null || !series.isArray()) {
            return;
        }
        for (JsonNode item : series) {
            String name = text(item, "name");
            String field = text(item, "field");
            if (StringUtils.hasText(name) && StringUtils.hasText(field)) {
                result.putIfAbsent(normalize(name), field);
            }
        }
    }

    private boolean mapSeries(JsonNode series, Map<String, String> fields) {
        if (series == null || !series.isArray()) {
            return false;
        }
        boolean changed = false;
        for (JsonNode item : series) {
            if (!(item instanceof ObjectNode node)) {
                continue;
            }
            String name = text(node, "name");
            String field = fields.get(normalize(name));
            if (StringUtils.hasText(field)) {
                node.put("field", field);
                changed = true;
            }
        }
        return changed;
    }

    private JsonNode findByLabel(JsonNode list, String label) {
        if (!StringUtils.hasText(label)) {
            return null;
        }
        for (JsonNode item : list) {
            if (label.equals(text(item, "label"))) {
                return item;
            }
        }
        return null;
    }

    private JsonNode findByLabelToken(JsonNode list, String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        for (JsonNode item : list) {
            String label = text(item, "label");
            if (label != null && label.contains(token)) {
                return item;
            }
        }
        return null;
    }

    private JsonNode findByLabelTokenWithoutDiff(JsonNode list, String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        for (JsonNode item : list) {
            String label = text(item, "label");
            if (label != null && label.contains(token) && !label.contains("差")) {
                return item;
            }
        }
        return findByLabelToken(list, token);
    }

    private JsonNode findByTitle(JsonNode list, String title) {
        if (!StringUtils.hasText(title)) {
            return null;
        }
        for (JsonNode item : list) {
            if (title.equals(text(item, "title"))) {
                return item;
            }
        }
        return null;
    }

    private void copyIfMissing(ObjectNode target, ObjectNode source, String key) {
        if (target.hasNonNull(key) && !target.get(key).isNull()
                && (target.get(key).isContainerNode() || StringUtils.hasText(target.get(key).asText()))) {
            return;
        }
        JsonNode value = source.get(key);
        if (value != null && !value.isNull()) {
            target.set(key, value.deepCopy());
        }
    }

    private ObjectNode object(ObjectNode parent, String key) {
        JsonNode value = parent.get(key);
        if (value instanceof ObjectNode node) {
            return node;
        }
        ObjectNode node = parent.putObject(key);
        return node;
    }

    private ArrayNode array(ObjectNode parent, String key) {
        JsonNode value = parent.get(key);
        if (value instanceof ArrayNode node) {
            return node;
        }
        ArrayNode node = parent.putArray(key);
        return node;
    }

    private boolean hasText(ObjectNode node, String key) {
        return StringUtils.hasText(text(node, key));
    }

    private boolean hasNonEmptyArray(ObjectNode node, String key) {
        JsonNode value = node.get(key);
        return value != null && value.isArray() && !value.isEmpty();
    }

    private String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
