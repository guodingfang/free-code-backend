package com.free.ai.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.client.knowledge.ComponentContractProvider;
import com.free.ai.client.page.PageResourceClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 生成结果的确定性校验：结构、元素 id、组件类型、父子关系、props 契约、资源引用。
 * <p>
 * 只做后端能确定判断的部分：{@code validated=true} 表示「结构 + 引用」通过，
 * 不担保渲染正确或业务语义正确。契约缺失、free-page 不可达都只降级为 warning。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PageSchemaValidator {

    private static final int MAX_ISSUES = 100;
    private static final Set<String> PRIMITIVE_TYPES = Set.of(
            "string", "number", "integer", "int", "long", "float", "double",
            "boolean", "bool", "object", "array");

    /** 需要数据绑定的展示型组件 */
    private static final Set<String> DATA_COMPONENTS = Set.of(
            "DataCard", "MetricCard", "LineChart", "BarChart", "PieChart",
            "DataTable", "Table", "Chart", "List");

    private static final Pattern VAR_REF = Pattern.compile("\\{\\{\\s*vars\\.([A-Za-z0-9_]+)");

    private final ComponentCatalogProvider catalogProvider;
    private final ComponentContractProvider contractProvider;
    private final PageResourceClient resourceClient;

    public ValidationResult validate(JsonNode schema) {
        List<ValidationIssue> errors = new ArrayList<>();
        List<ValidationIssue> warnings = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String coverage = "low";
        try {
            coverage = doValidate(schema, errors, warnings, seen);
        } catch (Exception e) {
            log.warn("PageSchema 校验异常，降级为未完全校验: {}", e.getMessage());
            add(warnings, seen, issue("RESOURCE_UNREACHABLE", "", null,
                    "校验过程异常，结果未完全校验"));
        }
        return ValidationResult.builder()
                .validated(errors.isEmpty())
                .errors(errors)
                .warnings(warnings)
                .catalogCoverage(coverage)
                .build();
    }

    private String doValidate(JsonNode schema, List<ValidationIssue> errors,
                              List<ValidationIssue> warnings, Set<String> seen) {
        if (schema == null || !schema.isObject()) {
            add(errors, seen, issue("SCHEMA_SHAPE", "", null, "PageSchema 必须是 JSON 对象"));
            return "low";
        }
        JsonNode elements = schema.get("elements");
        JsonNode elementsMap = schema.get("elementsMap");
        if (elements == null || !elements.isArray()) {
            add(errors, seen, issue("SCHEMA_SHAPE", "/elements", null, "缺少 elements 数组"));
        }
        if (elementsMap == null || !elementsMap.isObject()) {
            add(errors, seen, issue("SCHEMA_SHAPE", "/elementsMap", null, "缺少 elementsMap 对象"));
        }
        if (errors.size() > 0) {
            return "low";
        }

        Map<String, JsonNode> byId = new LinkedHashMap<>();
        Map<String, String> pathById = new LinkedHashMap<>();
        collectElements(elements, "/elements", byId, pathById, errors, seen);
        checkElementsMap(elementsMap, byId, errors, seen);
        if (elements.isEmpty()) {
            add(warnings, seen, issue("SCHEMA_SHAPE", "/elements", null,
                    "页面没有元素，生成结果为空白页"));
        }

        Catalog catalog = loadCatalog();
        if (catalog.types().isEmpty()) {
            add(warnings, seen, issue("RESOURCE_UNREACHABLE", "", null,
                    "组件目录不可用，已跳过组件类型与父子关系校验"));
        } else {
            checkComponentTypes(byId, catalog, errors, seen);
            checkChildTypes(byId, catalog, errors, seen);
        }
        String coverage = checkProps(byId, catalog, warnings, seen);
        checkResources(schema, warnings, errors, seen);
        checkBindingCoverage(elementsMap, warnings, seen);
        checkBindingRefs(schema, elementsMap, errors, warnings, seen);
        checkDataMapping(elementsMap, errors, seen);
        return coverage;
    }

    /**
     * 数据组件绑了 API 却没有字段映射，渲染时一定是空壳；作为可修复错误交给 repair。
     */
    private void checkDataMapping(JsonNode elementsMap, List<ValidationIssue> errors, Set<String> seen) {
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            JsonNode element = entry.getValue();
            JsonNode config = element.get("config");
            if (config == null || !config.isObject()) {
                continue;
            }
            JsonNode api = config.get("api");
            String apiId = api == null ? null : text(api, "apiId");
            if (!StringUtils.hasText(apiId)) {
                continue;
            }
            JsonNode props = config.get("props");
            String type = text(element, "type");
            boolean missing = false;
            if ("DataCard".equals(type)) {
                missing = !hasNonEmptyArray(props, "dataList") && !hasText(props, "dataField");
            } else if ("ChartPro".equals(type) || "Chart".equals(type)) {
                missing = !hasNonEmptyArray(props, "grids") && !hasNonEmptyArray(props, "series")
                        && !hasText(props, "dataField");
            } else if ("TablePro".equals(type) || "Table".equals(type)) {
                missing = !hasNonEmptyArray(props, "columns") && !hasText(props, "dataField");
            }
            if (missing) {
                add(errors, seen, issue("MISSING_DATA_MAPPING",
                        "/elementsMap/" + entry.getKey() + "/config/props",
                        entry.getKey(), "数据组件已绑定 API，但缺少 dataList / series / columns 字段映射"));
            }
        }
    }

    private boolean hasNonEmptyArray(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return false;
        }
        JsonNode value = node.get(field);
        return value != null && value.isArray() && !value.isEmpty();
    }

    private boolean hasText(JsonNode node, String field) {
        return StringUtils.hasText(text(node, field));
    }

    /**
     * 校验元素级绑定引用：apiId / dictType / {{ vars.x }} 必须能在页面里找到定义。
     */
    private void checkBindingRefs(JsonNode schema, JsonNode elementsMap,
                                  List<ValidationIssue> errors, List<ValidationIssue> warnings,
                                  Set<String> seen) {
        Set<String> apiIds = fieldNames(schema.get("apis"));
        Set<String> dictTypes = dictTypes(schema.get("dicts"));
        Set<String> variables = variableNames(schema.get("variables"));
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            JsonNode element = entry.getValue();
            JsonNode api = elementApi(element);
            if (api != null) {
                String apiId = text(api, "apiId");
                if (StringUtils.hasText(apiId) && !apiIds.contains(apiId)) {
                    add(errors, seen, issue("UNKNOWN_API",
                            "/elementsMap/" + entry.getKey() + "/config/api/apiId",
                            entry.getKey(), "apiId 不存在于页面 apis: " + apiId));
                }
                String dictType = text(api, "dictType");
                if (StringUtils.hasText(dictType) && !dictTypes.contains(dictType)) {
                    add(errors, seen, issue("UNKNOWN_DICT",
                            "/elementsMap/" + entry.getKey() + "/config/api/dictType",
                            entry.getKey(), "dictType 不存在于页面 dicts: " + dictType));
                }
            }
            Matcher matcher = VAR_REF.matcher(element.toString());
            while (matcher.find()) {
                String name = matcher.group(1);
                if (!variables.contains(name)) {
                    add(warnings, seen, issue("UNKNOWN_VARIABLE",
                            "/elementsMap/" + entry.getKey(),
                            entry.getKey(), "变量未在页面 variables 中定义: " + name));
                }
            }
        }
    }

    private JsonNode elementApi(JsonNode element) {
        JsonNode config = element.get("config");
        if (config != null && config.isObject()) {
            JsonNode api = config.get("api");
            if (api != null && api.isObject()) {
                return api;
            }
        }
        JsonNode api = element.get("api");
        return api != null && api.isObject() ? api : null;
    }

    private Set<String> fieldNames(JsonNode node) {
        Set<String> result = new HashSet<>();
        if (node != null && node.isObject()) {
            node.fieldNames().forEachRemaining(result::add);
        }
        return result;
    }

    private Set<String> dictTypes(JsonNode dicts) {
        Set<String> result = new HashSet<>();
        if (dicts == null) {
            return result;
        }
        if (dicts.isArray()) {
            for (JsonNode item : dicts) {
                String type = text(item, "dictType");
                if (StringUtils.hasText(type)) {
                    result.add(type);
                }
            }
        } else if (dicts.isObject()) {
            dicts.fieldNames().forEachRemaining(result::add);
        }
        return result;
    }

    private Set<String> variableNames(JsonNode variables) {
        Set<String> result = new HashSet<>();
        if (variables == null) {
            return result;
        }
        if (variables.isArray()) {
            for (JsonNode item : variables) {
                String name = firstText(item, "name", "code");
                if (StringUtils.hasText(name)) {
                    result.add(name);
                }
            }
        } else if (variables.isObject()) {
            variables.fieldNames().forEachRemaining(result::add);
        }
        return result;
    }

    private String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = text(node, field);
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    /**
     * 数据展示组件没有接口绑定、也没有变量引用：该组件大概率只是静态占位。
     */
    private void checkBindingCoverage(JsonNode elementsMap, List<ValidationIssue> warnings,
                                      Set<String> seen) {
        List<String> unbound = new ArrayList<>();
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            JsonNode element = entry.getValue();
            String type = text(element, "type");
            if (type == null || !DATA_COMPONENTS.contains(type)) {
                continue;
            }
            if (hasApiId(element)) {
                continue;
            }
            // 用 {{ vars.xxx }} 绑定的组件也算有数据来源
            if (element.toString().contains("{{ vars.")) {
                continue;
            }
            String id = text(element, "id");
            unbound.add(type + (StringUtils.hasText(id) ? "(" + id + ")" : ""));
        }
        if (!unbound.isEmpty()) {
            add(warnings, seen, issue("NO_DATA_BINDING", "/elements", null,
                    "以下数据组件没有接口绑定也没有变量引用，可能是静态占位："
                            + String.join("、", unbound.subList(0, Math.min(8, unbound.size())))
                            + (unbound.size() > 8 ? " 等 " + unbound.size() + " 个" : "")
                            + "；请先在数据源管理创建资源，或在平台变量中绑定"));
        }
    }

    private boolean hasApiId(JsonNode element) {
        JsonNode config = element.get("config");
        if (config != null && config.isObject()) {
            JsonNode api = config.get("api");
            if (api != null && api.isObject() && StringUtils.hasText(text(api, "apiId"))) {
                return true;
            }
        }
        // 兼容旧写法：元素顶层 api
        JsonNode api = element.get("api");
        return api != null && api.isObject() && StringUtils.hasText(text(api, "apiId"));
    }

    // ---------------------------------------------------------------- 结构

    private void collectElements(JsonNode elements, String path,
                                 Map<String, JsonNode> byId, Map<String, String> pathById,
                                 List<ValidationIssue> errors, Set<String> seen) {
        for (int i = 0; i < elements.size(); i++) {
            collectElement(elements.get(i), path + "/" + i, byId, pathById, errors, seen);
        }
    }

    private void collectElement(JsonNode node, String path,
                                Map<String, JsonNode> byId, Map<String, String> pathById,
                                List<ValidationIssue> errors, Set<String> seen) {
        if (node == null || !node.isObject()) {
            add(errors, seen, issue("ELEMENT_ID", path, null, "元素必须是 JSON 对象"));
            return;
        }
        String id = text(node, "id");
        if (!StringUtils.hasText(id)) {
            add(errors, seen, issue("ELEMENT_ID", path, null, "元素缺少 id"));
        } else if (byId.containsKey(id)) {
            add(errors, seen, issue("ELEMENT_ID", path, id, "元素 id 重复: " + id));
        } else {
            byId.put(id, node);
            pathById.put(id, path);
        }
        JsonNode children = node.get("elements");
        if (children == null || children.isNull()) {
            children = node.get("children");
        }
        if (children == null || children.isNull()) {
            return;
        }
        if (!children.isArray()) {
            add(errors, seen, issue("SCHEMA_SHAPE", path + "/children", id, "children 必须是数组"));
            return;
        }
        String elementPath = path;
        for (int i = 0; i < children.size(); i++) {
            collectElement(children.get(i), elementPath + "/children/" + i, byId, pathById, errors, seen);
        }
    }

    private void checkElementsMap(JsonNode elementsMap, Map<String, JsonNode> byId,
                                  List<ValidationIssue> errors, Set<String> seen) {
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if (!value.isObject()) {
                add(errors, seen, issue("ELEMENT_ID", "/elementsMap/" + key, key,
                        "elementsMap 的值必须是元素对象"));
                continue;
            }
            String declaredId = text(value, "id");
            if (StringUtils.hasText(declaredId) && !declaredId.equals(key)) {
                add(errors, seen, issue("ELEMENT_ID", "/elementsMap/" + key, key,
                        "elementsMap 的 key 与元素 id 不一致: " + declaredId));
            }
            if (!byId.containsKey(key)) {
                add(errors, seen, issue("ELEMENT_ID", "/elementsMap/" + key, key,
                        "elementsMap 中的元素未出现在 elements 树中"));
            }
        }
        for (String id : byId.keySet()) {
            if (!elementsMap.has(id)) {
                add(errors, seen, issue("ELEMENT_ID", "/elementsMap/" + id, id,
                        "元素缺少 elementsMap 条目"));
            }
        }
    }

    // ---------------------------------------------------------------- 组件

    private Catalog loadCatalog() {
        try {
            JsonNode catalog = catalogProvider.fetchCatalog();
            if (catalog == null || !catalog.isArray() || catalog.isEmpty()) {
                return Catalog.empty();
            }
            Set<String> types = new LinkedHashSet<>();
            Map<String, Set<String>> childTypes = new LinkedHashMap<>();
            for (JsonNode item : catalog) {
                String type = text(item, "type");
                if (!StringUtils.hasText(type)) {
                    continue;
                }
                types.add(type);
                Set<String> children = new LinkedHashSet<>();
                JsonNode node = item.get("childTypes");
                if (node != null && node.isArray()) {
                    for (JsonNode child : node) {
                        if (child.isTextual() && StringUtils.hasText(child.asText())) {
                            children.add(child.asText());
                        }
                    }
                }
                childTypes.put(type, children);
            }
            return new Catalog(types, childTypes);
        } catch (Exception e) {
            return Catalog.empty();
        }
    }

    private void checkComponentTypes(Map<String, JsonNode> byId, Catalog catalog,
                                     List<ValidationIssue> errors, Set<String> seen) {
        for (Map.Entry<String, JsonNode> entry : byId.entrySet()) {
            String type = text(entry.getValue(), "type");
            if (!StringUtils.hasText(type)) {
                add(errors, seen, issue("UNKNOWN_COMPONENT", "/elementsMap/" + entry.getKey(),
                        entry.getKey(), "元素缺少组件类型"));
            } else if ("Tab".equals(type) || "TabPanelPage".equals(type)) {
                // 标签页子组件由父级 Tabs 提供，目录里不一定单独注册
                continue;
            } else if (!catalog.types().contains(type)) {
                add(errors, seen, issue("UNKNOWN_COMPONENT", "/elementsMap/" + entry.getKey(),
                        entry.getKey(), "组件类型不在已启用目录中: " + type));
            }
        }
    }

    private void checkChildTypes(Map<String, JsonNode> byId, Catalog catalog,
                                 List<ValidationIssue> errors, Set<String> seen) {
        for (Map.Entry<String, JsonNode> entry : byId.entrySet()) {
            String parentId = entry.getKey();
            JsonNode parent = entry.getValue();
            String parentType = text(parent, "type");
            Set<String> allowed = catalog.childTypes().get(parentType);
            if (allowed == null || allowed.isEmpty()) {
                continue;
            }
            JsonNode children = parent.get("elements");
            if (children == null || children.isNull()) {
                children = parent.get("children");
            }
            if (children != null && children.isArray()) {
                for (JsonNode child : children) {
                    checkChildType(parentId, allowed, text(child, "id"), text(child, "type"),
                            errors, seen);
                }
            }
            for (Map.Entry<String, JsonNode> candidate : byId.entrySet()) {
                String candidateParent = text(candidate.getValue(), "parentId");
                if (parentId.equals(candidateParent)) {
                    checkChildType(parentId, allowed, candidate.getKey(),
                            text(candidate.getValue(), "type"), errors, seen);
                }
            }
        }
    }

    private void checkChildType(String parentId, Set<String> allowed, String childId,
                                String childType, List<ValidationIssue> errors, Set<String> seen) {
        if (!StringUtils.hasText(childId) || !StringUtils.hasText(childType)) {
            return;
        }
        if (!allowed.contains(childType)) {
            add(errors, seen, issue("CHILD_TYPE", "/elementsMap/" + childId, childId,
                    "父元素 " + parentId + " 不允许包含 " + childType + "，允许: " + allowed));
        }
    }

    // ---------------------------------------------------------------- props

    private String checkProps(Map<String, JsonNode> byId, Catalog catalog,
                              List<ValidationIssue> warnings, Set<String> seen) {
        Set<String> types = new LinkedHashSet<>();
        Set<String> withContract = new HashSet<>();
        Map<String, ComponentContractProvider.ComponentContract> contracts = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : byId.entrySet()) {
            String type = text(entry.getValue(), "type");
            if (!StringUtils.hasText(type)) {
                continue;
            }
            types.add(type);
            JsonNode propsNode = entry.getValue().get("props");
            String propsPath = "/elementsMap/" + entry.getKey() + "/props";
            if (propsNode == null || !propsNode.isObject()) {
                JsonNode config = entry.getValue().get("config");
                if (config != null && config.isObject()) {
                    propsNode = config.get("props");
                    propsPath = "/elementsMap/" + entry.getKey() + "/config/props";
                }
            }
            if (propsNode == null || !propsNode.isObject()) {
                continue;
            }
            ComponentContractProvider.ComponentContract contract = contracts.computeIfAbsent(
                    type, contractProvider::get);
            if (contract == null || !contract.available()) {
                continue;
            }
            if (!contract.hasProps()) {
                continue;
            }
            withContract.add(type);
            Map<String, JsonNode> flattened = new LinkedHashMap<>();
            flattenProps(propsNode, "", flattened);
            for (Map.Entry<String, JsonNode> prop : flattened.entrySet()) {
                String key = prop.getKey();
                JsonNode expected = findDeclared(contract.propsSchema(), key);
                String path = propsPath + "/" + key;
                if (expected == null) {
                    add(warnings, seen, issue("UNKNOWN_PROP", path, entry.getKey(),
                            "props." + key + " 未在组件契约中声明"));
                    continue;
                }
                checkPropType(expected, prop.getValue(), path, entry.getKey(), warnings, seen);
            }
        }
        if (types.isEmpty()) {
            return "low";
        }
        double ratio = (double) withContract.size() / types.size();
        if (ratio >= 0.9) {
            return "high";
        }
        if (ratio >= 0.6) {
            return "medium";
        }
        return "low";
    }

    private void flattenProps(JsonNode node, String prefix, Map<String, JsonNode> result) {
        var fields = node.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String key = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            JsonNode value = entry.getValue();
            if (value != null && value.isObject() && !value.isEmpty()) {
                flattenProps(value, key, result);
            } else {
                result.put(key, value);
            }
        }
    }

    private JsonNode findDeclared(JsonNode propsSchema, String key) {
        JsonNode exact = propsSchema.get(key);
        if (exact != null) {
            return exact;
        }
        String top = key.contains(".") ? key.substring(0, key.indexOf('.')) : key;
        JsonNode topNode = propsSchema.get(top);
        if (topNode != null) {
            return topNode;
        }
        var names = propsSchema.fieldNames();
        while (names.hasNext()) {
            String declared = names.next();
            if (declared.startsWith(key + ".") || declared.startsWith(key + "[")) {
                return propsSchema.get(declared);
            }
        }
        return null;
    }

    private void checkPropType(JsonNode expected, JsonNode value, String path, String elementId,
                               List<ValidationIssue> warnings, Set<String> seen) {
        if (value == null || value.isNull()) {
            return;
        }
        if (expected.isTextual()) {
            String type = expected.asText().toLowerCase(Locale.ROOT);
            if (PRIMITIVE_TYPES.contains(type) && !matchesType(type, value)) {
                add(warnings, seen, issue("PROP_TYPE", path, elementId,
                        "props." + lastSegment(path) + " 期望 " + type + "，实际为 " + actualType(value)));
            }
            return;
        }
        if (!expected.isObject()) {
            return;
        }
        if (expected.path("opaque").asBoolean(false)) {
            return;
        }
        String type = expected.path("type").asText("").toLowerCase(Locale.ROOT);
        if (!PRIMITIVE_TYPES.contains(type)) {
            return;
        }
        if (!matchesType(type, value)) {
            add(warnings, seen, issue("PROP_TYPE", path, elementId,
                    "props." + lastSegment(path) + " 期望 " + type + "，实际为 " + actualType(value)));
        }
    }

    private boolean matchesType(String expected, JsonNode value) {
        return switch (expected) {
            case "string" -> value.isTextual();
            case "number", "float", "double" -> value.isNumber();
            case "integer", "int", "long" -> value.isIntegralNumber() || value.isNumber();
            case "boolean", "bool" -> value.isBoolean();
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            default -> true;
        };
    }

    private String actualType(JsonNode value) {
        if (value.isTextual()) {
            return "string";
        }
        if (value.isNumber()) {
            return "number";
        }
        if (value.isBoolean()) {
            return "boolean";
        }
        if (value.isArray()) {
            return "array";
        }
        if (value.isObject()) {
            return "object";
        }
        return value.getNodeType().name().toLowerCase(Locale.ROOT);
    }

    private String lastSegment(String path) {
        int index = path.lastIndexOf('/');
        return index >= 0 ? path.substring(index + 1) : path;
    }

    // ---------------------------------------------------------------- 资源

    private void checkResources(JsonNode schema, List<ValidationIssue> warnings,
                                List<ValidationIssue> errors, Set<String> seen) {
        PageResourceClient.ResourceSnapshot snapshot = resourceClient.snapshot();

        Map<String, String> dataSources = collectApiDataSources(schema);
        if (!dataSources.isEmpty()) {
            if (snapshot.dataSourceAvailable()) {
                for (Map.Entry<String, String> entry : dataSources.entrySet()) {
                    if (!snapshot.dataSources().contains(entry.getKey())) {
                        add(errors, seen, issue("MISSING_RESOURCE", entry.getValue(), null,
                                "数据源不存在: " + entry.getKey()));
                    }
                }
            } else {
                add(warnings, seen, issue("RESOURCE_UNREACHABLE", "/apis", null,
                        "数据源清单不可用，已跳过数据源引用校验"));
            }
        }

        Map<String, String> dicts = collectDictRefs(schema);
        if (!dicts.isEmpty()) {
            if (snapshot.dictAvailable()) {
                for (Map.Entry<String, String> entry : dicts.entrySet()) {
                    if (!snapshot.dictTypes().contains(entry.getKey())) {
                        add(errors, seen, issue("MISSING_RESOURCE", entry.getValue(), null,
                                "字典类型不存在: " + entry.getKey()));
                    }
                }
            } else {
                add(warnings, seen, issue("RESOURCE_UNREACHABLE", "/dicts", null,
                        "字典清单不可用，已跳过字典引用校验"));
            }
        }

        // 页面变量是“定义”，不是全局资源引用；引用未定义变量由 UNKNOWN_VARIABLE 负责
        String moduleId = text(schema, "moduleId");
        if (StringUtils.hasText(moduleId)) {
            if (snapshot.moduleAvailable()) {
                if (!snapshot.moduleKeys().contains(moduleId)) {
                    add(errors, seen, issue("MISSING_RESOURCE", "/moduleId", null,
                            "模块不存在: " + moduleId));
                }
            } else {
                add(warnings, seen, issue("RESOURCE_UNREACHABLE", "/moduleId", null,
                        "模块清单不可用，已跳过模块引用校验"));
            }
        }
    }

    private Map<String, String> collectApiDataSources(JsonNode schema) {
        Map<String, String> result = new LinkedHashMap<>();
        JsonNode apis = schema.get("apis");
        if (apis == null || !apis.isObject()) {
            return result;
        }
        var fields = apis.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            JsonNode api = entry.getValue();
            if (api == null || !api.isObject()) {
                continue;
            }
            String code = text(api, "dataSourceCode");
            String field = "dataSourceCode";
            if (!StringUtils.hasText(code)) {
                code = text(api, "dataSourceId");
                field = "dataSourceId";
            }
            if (StringUtils.hasText(code)) {
                result.putIfAbsent(code, "/apis/" + entry.getKey() + "/" + field);
            }
        }
        return result;
    }

    private Map<String, String> collectDictRefs(JsonNode schema) {
        Map<String, String> result = new LinkedHashMap<>();
        JsonNode dicts = schema.get("dicts");
        if (dicts != null && dicts.isObject()) {
            var fields = dicts.fields();
            while (fields.hasNext()) {
                String key = fields.next().getKey();
                if (StringUtils.hasText(key)) {
                    result.putIfAbsent(key, "/dicts/" + key);
                }
            }
        } else if (dicts != null && dicts.isArray()) {
            for (JsonNode item : dicts) {
                String type = text(item, "dictType");
                if (!StringUtils.hasText(type)) {
                    type = text(item, "code");
                }
                if (StringUtils.hasText(type)) {
                    result.putIfAbsent(type, "/dicts");
                }
            }
        }
        collectDictRefs(schema.get("elements"), "/elements", result);
        return result;
    }

    private void collectDictRefs(JsonNode node, String path, Map<String, String> result) {
        if (node == null) {
            return;
        }
        if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                collectDictRefs(node.get(i), path + "/" + i, result);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        var fields = node.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if (("dictType".equals(key) || "dictCode".equals(key)) && value.isTextual()
                    && StringUtils.hasText(value.asText())) {
                result.putIfAbsent(value.asText(), path + "/" + key);
            }
            collectDictRefs(value, path + "/" + key, result);
        }
    }

    private Map<String, String> collectVariableRefs(JsonNode schema) {
        Map<String, String> result = new LinkedHashMap<>();
        JsonNode variables = schema.get("variables");
        if (variables != null && variables.isObject()) {
            var fields = variables.fields();
            while (fields.hasNext()) {
                String key = fields.next().getKey();
                if (StringUtils.hasText(key)) {
                    result.putIfAbsent(key, "/variables/" + key);
                }
            }
        } else if (variables != null && variables.isArray()) {
            for (int i = 0; i < variables.size(); i++) {
                JsonNode item = variables.get(i);
                String code = text(item, "code");
                if (!StringUtils.hasText(code)) {
                    code = text(item, "name");
                }
                if (StringUtils.hasText(code)) {
                    result.putIfAbsent(code, "/variables/" + i);
                }
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- 工具

    private String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private ValidationIssue issue(String code, String path, String elementId, String message) {
        return ValidationIssue.builder()
                .code(code)
                .path(path)
                .elementId(elementId)
                .message(message)
                .build();
    }

    private void add(List<ValidationIssue> target, Set<String> seen, ValidationIssue issue) {
        if (target.size() >= MAX_ISSUES) {
            return;
        }
        String key = issue.getCode() + "|" + issue.getPath() + "|" + issue.getMessage();
        if (seen.add(key)) {
            target.add(issue);
        }
    }

    private record Catalog(Set<String> types, Map<String, Set<String>> childTypes) {
        static Catalog empty() {
            return new Catalog(Set.of(), Map.of());
        }
    }
}
