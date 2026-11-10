package com.free.knowledge.service.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.free.knowledge.util.HashUtils;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 从 PageSchema 抽取可检索摘要。
 * <p>
 * PageSchema 的元素内部结构由前端定义，这里只读取约定字段：
 * {@code elements / elementsMap / apis / dicts / variables / events}。
 * 抽取逻辑必须宽松——未知结构忽略即可，不能因为某个字段形状异常导致整页索引失败。
 */
@Component
public class PageSchemaExtractor {

    /** 抽取逻辑版本；算法变化时递增，纳入 schemaHash，触发重新索引 */
    public static final String EXTRACTOR_VERSION = "page-extract-v2";

    private static final int MAX_SUMMARY_CHARS = 1_000;
    private static final int MAX_LISTED = 8;

    private final ObjectMapper canonicalMapper = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    public Extracted extract(Map<String, Object> schema) {
        Map<String, Object> safeSchema = schema == null ? Map.of() : schema;

        List<Map<String, Object>> elementMaps = collectElements(safeSchema);
        List<String> elementTypes = new ArrayList<>();
        List<Map<String, Object>> elements = new ArrayList<>();
        List<Map<String, Object>> bindings = new ArrayList<>();
        Set<String> dictTypes = new LinkedHashSet<>();

        for (Map<String, Object> element : elementMaps) {
            String id = asString(element.get("id"));
            String type = asString(element.get("type"));
            if (type != null && !type.isBlank()) {
                elementTypes.add(type);
            }
            collectDictTypes(element, dictTypes);

            Map<String, Object> summaryElement = new LinkedHashMap<>();
            putIfPresent(summaryElement, "id", id);
            putIfPresent(summaryElement, "type", type);
            putIfPresent(summaryElement, "parentId", asString(element.get("parentId")));
            Map<String, Object> config = asMap(element.get("config"));
            Map<String, Object> apiConfig = asMap(config.get("api"));
            String api = asString(element.get("api"));
            if ((api == null || api.isBlank()) && apiConfig != null) {
                api = asString(apiConfig.get("apiId"));
            }
            putIfPresent(summaryElement, "api", api);
            Map<String, Object> apiBinding = bindingApi(apiConfig);
            if (!apiBinding.isEmpty()) {
                summaryElement.put("apiBinding", apiBinding);
            }
            Map<String, Object> props = bindingProps(type, element);
            if (!props.isEmpty()) {
                summaryElement.put("props", props);
            }
            elements.add(summaryElement);

            if (api != null || id != null) {
                Map<String, Object> binding = new LinkedHashMap<>();
                putIfPresent(binding, "elementId", id);
                putIfPresent(binding, "type", type);
                putIfPresent(binding, "api", api);
                bindings.add(binding);
            }
        }

        Map<String, Object> apis = asMap(safeSchema.get("apis"));
        List<String> apiCodes = new ArrayList<>(apis.keySet());
        List<String> dataSourceCodes = extractDataSourceCodes(apis);

        Object dicts = safeSchema.get("dicts");
        if (dicts instanceof Map<?, ?> dictMap) {
            for (Object key : dictMap.keySet()) {
                if (key != null) {
                    dictTypes.add(String.valueOf(key));
                }
            }
        } else if (dicts instanceof Collection<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    String code = asString(map.get("dictType"));
                    if (code == null) {
                        code = asString(map.get("code"));
                    }
                    if (code != null) {
                        dictTypes.add(code);
                    }
                }
            }
        }

        Object variables = safeSchema.get("variables");
        List<String> variableCodes = new ArrayList<>();
        if (variables instanceof Map<?, ?> variableMap) {
            for (Object key : variableMap.keySet()) {
                if (key != null) {
                    variableCodes.add(String.valueOf(key));
                }
            }
        } else if (variables instanceof Collection<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    String code = asString(map.get("code"));
                    if (code == null) {
                        code = asString(map.get("name"));
                    }
                    if (code != null) {
                        variableCodes.add(code);
                    }
                }
            }
        }

        List<String> sortedTypes = elementTypes.stream().distinct().sorted().toList();
        List<String> sortedDicts = dictTypes.stream().sorted().toList();
        List<String> sortedVariables = variableCodes.stream().distinct().sorted().toList();
        List<String> sortedApis = apiCodes.stream().distinct().sorted().toList();
        List<String> sortedDataSources = dataSourceCodes.stream().distinct().sorted().toList();

        String pageName = asString(safeSchema.get("pageName"));
        Long moduleId = asLong(safeSchema.get("moduleId"));
        Integer version = asInt(safeSchema.get("version"));
        String summary = buildSummary(pageName, elements.size(), elementTypes, sortedApis,
                sortedDataSources, sortedDicts, sortedVariables);
        String schemaHash = canonicalHash(safeSchema);

        return new Extracted(pageName, moduleId, version, summary, sortedTypes, sortedApis,
                sortedDicts, sortedVariables, sortedDataSources, elements.size(),
                elements, apis, dicts, variables, bindings, safeSchema.get("events"), schemaHash);
    }

    private List<Map<String, Object>> collectElements(Map<String, Object> schema) {
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        Object elementsMap = schema.get("elementsMap");
        if (elementsMap instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getValue() instanceof Map<?, ?> elementMap) {
                    Map<String, Object> element = toStringKeyMap(elementMap);
                    String id = asString(element.get("id"));
                    String key = id == null ? String.valueOf(entry.getKey()) : id;
                    element.putIfAbsent("id", key);
                    byId.putIfAbsent(key, element);
                }
            }
        }
        Object elements = schema.get("elements");
        if (elements instanceof Collection<?> list) {
            for (Object item : list) {
                collectElementTree(item, byId);
            }
        }
        return new ArrayList<>(byId.values());
    }

    private void collectElementTree(Object node, Map<String, Map<String, Object>> byId) {
        if (!(node instanceof Map<?, ?> raw)) {
            return;
        }
        Map<String, Object> element = toStringKeyMap(raw);
        String id = asString(element.get("id"));
        if (id != null) {
            byId.putIfAbsent(id, element);
        }
        Object children = element.get("children");
        if (children instanceof Collection<?> list) {
            for (Object child : list) {
                collectElementTree(child, byId);
            }
        }
    }

    private void collectDictTypes(Object node, Set<String> dictTypes) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                Object value = entry.getValue();
                if (("dictType".equals(key) || "dictCode".equals(key)) && value instanceof String text
                        && !text.isBlank()) {
                    dictTypes.add(text);
                }
                collectDictTypes(value, dictTypes);
            }
        } else if (node instanceof Collection<?> list) {
            for (Object item : list) {
                collectDictTypes(item, dictTypes);
            }
        }
    }

    private List<String> extractDataSourceCodes(Map<String, Object> apis) {
        List<String> result = new ArrayList<>();
        for (Object value : apis.values()) {
            if (!(value instanceof Map<?, ?> api)) {
                continue;
            }
            String code = asString(api.get("dataSourceCode"));
            if (code == null && api.get("dataSourceId") != null) {
                code = String.valueOf(api.get("dataSourceId"));
            }
            if (code != null && !code.isBlank()) {
                result.add(code);
            }
        }
        return result;
    }

    private String buildSummary(String pageName, int componentCount, List<String> elementTypes,
                                List<String> apiCodes, List<String> dataSourceCodes,
                                List<String> dictTypes, List<String> variableCodes) {
        StringBuilder sb = new StringBuilder();
        sb.append("页面「").append(pageName == null || pageName.isBlank() ? "未命名" : pageName).append("」");
        sb.append("，共 ").append(componentCount).append(" 个组件");
        Map<String, Integer> typeCounts = new LinkedHashMap<>();
        for (String type : elementTypes) {
            typeCounts.merge(type, 1, Integer::sum);
        }
        if (!typeCounts.isEmpty()) {
            List<Map.Entry<String, Integer>> entries = new ArrayList<>(typeCounts.entrySet());
            entries.sort((a, b) -> {
                int byCount = Integer.compare(b.getValue(), a.getValue());
                return byCount != 0 ? byCount : a.getKey().compareTo(b.getKey());
            });
            String types = entries.stream().limit(MAX_LISTED)
                    .map(e -> e.getValue() > 1 ? e.getKey() + "×" + e.getValue() : e.getKey())
                    .reduce((a, b) -> a + "、" + b).orElse("");
            sb.append("：").append(types).append(entries.size() > MAX_LISTED ? " 等" : "");
        }
        if (!apiCodes.isEmpty()) {
            sb.append("；引用接口 ").append(joinLimited(apiCodes));
        }
        if (!dataSourceCodes.isEmpty()) {
            sb.append("；数据源 ").append(joinLimited(dataSourceCodes));
        }
        if (!dictTypes.isEmpty()) {
            sb.append("；字典 ").append(joinLimited(dictTypes));
        }
        if (!variableCodes.isEmpty()) {
            sb.append("；变量 ").append(joinLimited(variableCodes));
        }
        sb.append("。");
        String summary = sb.toString();
        return summary.length() > MAX_SUMMARY_CHARS ? summary.substring(0, MAX_SUMMARY_CHARS) : summary;
    }

    private String joinLimited(List<String> values) {
        return values.stream().limit(MAX_LISTED).reduce((a, b) -> a + "、" + b).orElse("")
                + (values.size() > MAX_LISTED ? " 等" : "");
    }

    private String canonicalHash(Map<String, Object> schema) {
        try {
            return HashUtils.sha256(canonicalMapper.writeValueAsString(new TreeMap<>(schema)));
        } catch (JsonProcessingException e) {
            // 理论上不会发生（schema 来自 Jackson 反序列化）；退化为字符串哈希
            return HashUtils.sha256(String.valueOf(schema));
        }
    }

    private Map<String, Object> bindingApi(Map<String, Object> apiConfig) {
        if (apiConfig == null || apiConfig.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        putIfPresent(result, "apiId", asString(apiConfig.get("apiId")));
        putIfPresent(result, "sourceField", asString(apiConfig.get("sourceField")));
        putIfPresent(result, "dictType", asString(apiConfig.get("dictType")));
        Object transforms = trimValue(apiConfig.get("transforms"), 0);
        if (transforms != null) {
            result.put("transforms", transforms);
        }
        return result;
    }

    /**
     * 只保留“怎么绑定数据”的 props，供参考页面注入；不复制样式与业务文案。
     */
    private Map<String, Object> bindingProps(String type, Map<String, Object> element) {
        if (type == null) {
            return Map.of();
        }
        Map<String, Object> config = asMap(element.get("config"));
        Map<String, Object> props = asMap(config.get("props"));
        if (props == null || props.isEmpty()) {
            return Map.of();
        }
        List<String> keys = switch (type) {
            case "DataCard", "MetricCard" ->
                    List.of("dataList", "dataField", "labelField", "valueField",
                            "showIcon", "icon", "iconSize", "emptyText");
            case "ChartPro", "Chart" ->
                    List.of("dataField", "xField", "series", "yAxis", "title", "grids");
            case "TablePro", "Table" ->
                    List.of("dataField", "columns", "pagination", "rowKey");
            case "Select", "Cascader", "DatePickerRange", "Input", "InputNumber" ->
                    List.of("formItem", "placeholder", "mode", "multiple", "allowClear", "options");
            case "SearchForm" -> List.of("layout");
            case "CardPro" -> List.of("title");
            case "Grid" -> List.of("columns", "gap", "gutter");
            default -> List.of();
        };
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : keys) {
            Object value = props.get(key);
            Object trimmed = trimValue(value, 0);
            if (trimmed != null) {
                result.put(key, trimmed);
            }
        }
        return result;
    }

    private Object trimValue(Object value, int depth) {
        if (value == null || depth > 6) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object child = trimValue(entry.getValue(), depth + 1);
                if (child != null) {
                    result.put(String.valueOf(entry.getKey()), child);
                }
                if (result.size() >= 20) {
                    break;
                }
            }
            return result.isEmpty() ? null : result;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> result = new ArrayList<>();
            for (Object item : collection) {
                Object child = trimValue(item, depth + 1);
                if (child != null) {
                    result.add(child);
                }
                if (result.size() >= 20) {
                    break;
                }
            }
            return result.isEmpty() ? null : result;
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        return null;
    }

    private Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        return toStringKeyMap(map);
    }

    private Map<String, Object> toStringKeyMap(Map<?, ?> map) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    private void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private String asString(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        return null;
    }

    private Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Integer asInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public record Extracted(String pageName, Long moduleId, Integer version, String summary,
                            List<String> elementTypes, List<String> apiCodes, List<String> dictTypes,
                            List<String> variableCodes, List<String> dataSourceCodes, int componentCount,
                            List<Map<String, Object>> elements, Map<String, Object> apis, Object dicts,
                            Object variables, List<Map<String, Object>> bindings, Object events,
                            String schemaHash) {
    }
}
