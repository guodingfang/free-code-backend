package com.free.ai.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.knowledge.ComponentContractProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 组件 props 契约校验。
 * <p>
 * 从 {@link PageSchemaValidator} 抽出：只负责“组件声明的 props 是否存在、类型是否匹配、
 * 契约覆盖率是多少”，不处理结构、父子关系或资源引用。
 */
@Component
@RequiredArgsConstructor
public class ComponentPropsChecker {

    private static final int MAX_ISSUES = 100;

    private static final Set<String> PRIMITIVE_TYPES = Set.of(
            "string", "number", "integer", "int", "long", "float", "double",
            "boolean", "bool", "object", "array");

    private final ComponentContractProvider contractProvider;

    /**
     * @return high / medium / low 契约覆盖率
     */
    public String check(Map<String, JsonNode> byId, List<ValidationIssue> warnings, Set<String> seen) {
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
            if (contract == null || !contract.available() || !contract.hasProps()) {
                continue;
            }
            withContract.add(type);
            Map<String, JsonNode> flattened = new LinkedHashMap<>();
            flattenProps(propsNode, "", flattened);
            for (Map.Entry<String, JsonNode> prop : flattened.entrySet()) {
                checkProp(entry.getKey(), propsPath, prop, contract, warnings, seen);
            }
        }
        if (types.isEmpty()) {
            return "low";
        }
        double ratio = (double) withContract.size() / types.size();
        if (ratio >= 0.9) {
            return "high";
        }
        return ratio >= 0.6 ? "medium" : "low";
    }

    private void checkProp(String elementId, String propsPath, Map.Entry<String, JsonNode> prop,
                           ComponentContractProvider.ComponentContract contract,
                           List<ValidationIssue> warnings, Set<String> seen) {
        String key = prop.getKey();
        JsonNode expected = findDeclared(contract.propsSchema(), key);
        String path = propsPath + "/" + key;
        if (expected == null) {
            add(warnings, seen, issue("UNKNOWN_PROP", path, elementId,
                    "props." + key + " 未在组件契约中声明"));
            return;
        }
        checkPropType(expected, prop.getValue(), path, elementId, warnings, seen);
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
                add(warnings, seen, typeIssue(type, value, path, elementId));
            }
            return;
        }
        if (!expected.isObject() || expected.path("opaque").asBoolean(false)) {
            return;
        }
        String type = expected.path("type").asText("").toLowerCase(Locale.ROOT);
        if (PRIMITIVE_TYPES.contains(type) && !matchesType(type, value)) {
            add(warnings, seen, typeIssue(type, value, path, elementId));
        }
    }

    private ValidationIssue typeIssue(String expected, JsonNode value, String path, String elementId) {
        return issue("PROP_TYPE", path, elementId,
                "props." + lastSegment(path) + " 期望 " + expected + "，实际为 " + actualType(value));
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
        if (value.isIntegralNumber()) {
            return "integer";
        }
        if (value.isNumber()) {
            return "number";
        }
        if (value.isBoolean()) {
            return "boolean";
        }
        if (value.isObject()) {
            return "object";
        }
        if (value.isArray()) {
            return "array";
        }
        return value.getNodeType().name().toLowerCase(Locale.ROOT);
    }

    private String lastSegment(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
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
        String key = issue.getCode() + "|" + issue.getPath() + "|" + issue.getElementId();
        if (target.size() < MAX_ISSUES && seen.add(key)) {
            target.add(issue);
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? "" : value.asText("");
    }
}
