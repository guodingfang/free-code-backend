package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 从 Plan JSON 中提取被引用的业务编码。
 * <p>
 * 只认约定字段：{@code dictType(s)}、{@code dataSourceCode(s)}、{@code metricCode(s)}。
 * 递归遍历，值可以是字符串或字符串数组；大小写不敏感，统一去重并保留出现顺序。
 * 这是「按需注入」的入口：只把 Plan 真正提到过的字典 / 数据源 / 指标带进生成上下文。
 */
public final class PlanCodeExtractor {

    private static final String DICT = "dict";
    private static final String DATA_SOURCE = "dataSource";
    private static final String METRIC = "metric";

    private PlanCodeExtractor() {
    }

    public static Extracted extract(JsonNode plan, int maxEach) {
        Set<String> dictTypes = new LinkedHashSet<>();
        Set<String> dataSourceCodes = new LinkedHashSet<>();
        Set<String> metricCodes = new LinkedHashSet<>();
        if (plan != null) {
            walk(plan, dictTypes, dataSourceCodes, metricCodes, Math.max(1, maxEach));
        }
        return new Extracted(dictTypes, dataSourceCodes, metricCodes);
    }

    private static void walk(JsonNode node, Set<String> dicts, Set<String> dataSources,
                             Set<String> metrics, int maxEach) {
        if (node == null) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                walk(item, dicts, dataSources, metrics, maxEach);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        var fields = node.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String key = entry.getKey() == null ? "" : entry.getKey().toLowerCase(Locale.ROOT);
            JsonNode value = entry.getValue();
            String kind = kindOf(key);
            if (kind != null) {
                collect(value, kind, dicts, dataSources, metrics, maxEach);
            }
            walk(value, dicts, dataSources, metrics, maxEach);
        }
    }

    private static String kindOf(String key) {
        if ("dicttype".equals(key) || "dicttypes".equals(key)) {
            return DICT;
        }
        if ("datasourcecode".equals(key) || "datasourcecodes".equals(key)) {
            return DATA_SOURCE;
        }
        if ("metriccode".equals(key) || "metriccodes".equals(key)) {
            return METRIC;
        }
        return null;
    }

    private static void collect(JsonNode value, String kind, Set<String> dicts,
                                Set<String> dataSources, Set<String> metrics, int maxEach) {
        Set<String> target = switch (kind) {
            case DICT -> dicts;
            case DATA_SOURCE -> dataSources;
            default -> metrics;
        };
        if (target.size() >= maxEach) {
            return;
        }
        if (value == null || value.isNull()) {
            return;
        }
        if (value.isValueNode()) {
            add(target, value.asText(), maxEach);
            return;
        }
        if (value.isArray()) {
            for (JsonNode item : value) {
                if (item.isValueNode()) {
                    add(target, item.asText(), maxEach);
                }
                if (target.size() >= maxEach) {
                    return;
                }
            }
        }
    }

    private static void add(Set<String> target, String raw, int maxEach) {
        if (!StringUtils.hasText(raw) || target.size() >= maxEach) {
            return;
        }
        String value = raw.trim();
        if (value.length() > 100) {
            value = value.substring(0, 100);
        }
        target.add(value);
    }

    public record Extracted(Set<String> dictTypes,
                            Set<String> dataSourceCodes,
                            Set<String> metricCodes) {
    }
}
