package com.free.knowledge.service.support;

import com.free.knowledge.model.entity.ComponentContract;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从 free-page 的组件描述符（Mongo {@code component_schemas.schema}，即前端 *Schema.ts 的
 * {@code {attrs, config, events, slots}}）派生机器可读契约。
 * <p>
 * 描述符面向编辑器，只说明属性面板怎么画；本类把它翻译成 AI / 校验器能直接用的形态：
 * 属性路径、数据类型、取值范围、默认值、哪些属性接数据源。派生规则必须宽松——未知控件
 * 记为 {@code opaque}，不能让一个奇怪的 attrs 条目导致整份契约失败。
 * <p>
 * 规则变化时递增 {@link #DERIVER_VERSION}，与 {@code schema_source} 一起用于判断是否需要重新派生。
 */
@Component
public class ComponentContractDeriver {

    public static final String DERIVER_VERSION = "component-contract-v1";

    private static final String ATTR_TYPE_TITLE = "Title";
    private static final String ATTR_TYPE_FUNCTION = "function";

    /** 自定义编辑器：候选值来自数据源返回（contract.responseData）的字段 */
    private static final String RENDERER_RESPONSE_FIELD = "ResponseFieldSelect";
    /** 自定义编辑器：配置字段名，值是对象，键取自数据系列 */
    private static final String RENDERER_CONFIG_FIELD = "ConfigFieldEditor";

    private static final Map<String, String> CONTROL_TYPES = Map.ofEntries(
            Map.entry("Switch", "boolean"),
            Map.entry("Checkbox", "boolean"),
            Map.entry("Input", "string"),
            Map.entry("Textarea", "string"),
            Map.entry("Select", "string"),
            Map.entry("Radio", "string"),
            Map.entry("RadioGroup", "string"),
            Map.entry("DatePicker", "string"),
            Map.entry("TimePicker", "string"),
            Map.entry("Cascader", "string"),
            Map.entry("InputNumber", "number"),
            Map.entry("Slider", "number"),
            Map.entry("Rate", "number"),
            Map.entry("FieldNameSelect", "string"),
            Map.entry(RENDERER_RESPONSE_FIELD, "string"),
            // ConfigFieldEditor 选的是「接口返回里哪个字段承载显隐配置」，值是**字段名**（字符串）；
            // 对象是那个字段在响应里的值，不是这个属性的值。早先映射成 object，
            // 导致模型按说明正确地写字符串反被判 PROP_TYPE，属于契约派生的错。
            Map.entry(RENDERER_CONFIG_FIELD, "string"),
            // 以下自定义编辑器只推断容器类型，内部结构未知（不标 binding）
            Map.entry("TableColumns", "array"),
            Map.entry("RowsEditor", "array"),
            Map.entry("OptionsEditor", "array"),
            Map.entry("DataCardItems", "array"),
            Map.entry("TabSetting", "array"),
            Map.entry("SeriesEditor", "array"),
            Map.entry("DataArrayEditor", "array"),
            Map.entry("PieDataEditor", "array"),
            Map.entry("ChartGridEditor", "array"));

    /**
     * 派生契约；描述符为空时返回 null（composite 组件没有描述符）。
     */
    public ComponentContract derive(Map<String, Object> schema) {
        if (schema == null || schema.isEmpty()) {
            return null;
        }
        Map<String, Object> config = asMap(schema.get("config"));
        Map<String, Object> props = new LinkedHashMap<>();
        List<String> responseFields = new ArrayList<>();
        List<Map<String, Object>> configFieldBindings = new ArrayList<>();
        String group = null;

        for (Object raw : asList(schema.get("attrs"))) {
            Map<String, Object> attr = asMap(raw);
            if (attr.isEmpty()) {
                continue;
            }
            String attrType = text(attr.get("type"));
            if (ATTR_TYPE_TITLE.equalsIgnoreCase(attrType)) {
                group = firstNonBlank(text(attr.get("label")), text(attr.get("key")));
                continue;
            }
            List<String> path = pathOf(attr);
            if (path.isEmpty()) {
                continue;
            }
            String key = String.join(".", path);
            boolean function = ATTR_TYPE_FUNCTION.equalsIgnoreCase(attrType);
            String control = function ? text(attr.get("rendererName")) : attrType;
            if (control == null) {
                control = attrType;
            }
            boolean responseField = RENDERER_RESPONSE_FIELD.equalsIgnoreCase(control);
            boolean configField = RENDERER_CONFIG_FIELD.equalsIgnoreCase(control);

            Map<String, Object> descriptor = new LinkedHashMap<>();
            descriptor.put("path", path);
            putIfText(descriptor, "control", control);
            descriptor.put("type", typeOfControl(control));
            putIfText(descriptor, "label", text(attr.get("label")));
            putIfText(descriptor, "group", group);
            putIfText(descriptor, "help", text(attr.get("help")));
            List<Object> options = optionValues(attr);
            if (!options.isEmpty()) {
                descriptor.put("enum", options);
                // 枚举值的真实类型比控件推断更可信：Title.level 的控件是 Input（推断成 string），
                // 但候选值是 [1..6] 数字 —— 保留 string 会让校验器要求字符串，
                // 而模型写整数其实是对的，产生大量假 PROP_TYPE 告警。
                alignTypeWithEnum(descriptor, options);
            }
            if (responseField || configField) {
                descriptor.put("binding", true);
            } else if (function) {
                // 认不出的自定义编辑器：保留控件名，校验时只告警
                descriptor.put("opaque", true);
            }
            props.putIfAbsent(key, descriptor);

            if (responseField) {
                responseFields.add(key);
            }
            if (configField) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("prop", key);
                String target = text(asMap(attr.get("props")).get("target"));
                putIfText(entry, "target", target);
                configFieldBindings.add(entry);
            }
        }

        applyDefaults(props, asMap(config.get("props")), new ArrayList<>());

        ComponentContract contract = new ComponentContract();
        contract.setProps(props.isEmpty() ? null : props);
        contract.setEvents(normalizeNamedList(schema.get("events")));
        contract.setSlots(normalizeNamedList(schema.get("slots")));
        contract.setBinding(buildBinding(responseFields, configFieldBindings));
        Map<String, Object> styleDefaults = asMap(config.get("style"));
        contract.setStyleDefaults(styleDefaults.isEmpty() ? null : styleDefaults);

        boolean empty = contract.getProps() == null
                && contract.getEvents() == null
                && contract.getSlots() == null
                && contract.getBinding() == null
                && contract.getStyleDefaults() == null;
        return empty ? null : contract;
    }

    /**
     * 把 config.props 的默认值补进属性描述。嵌套对象递归展开成点分路径；
     * attrs 里没声明的键按默认值推断类型补一条，避免 AI 以为它不能写。
     */
    private void applyDefaults(Map<String, Object> props, Map<String, Object> defaults, List<String> parentPath) {
        for (Map.Entry<String, Object> entry : defaults.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            Object value = entry.getValue();
            List<String> path = new ArrayList<>(parentPath);
            path.add(key);
            if (value instanceof Map<?, ?> nested && !nested.isEmpty()) {
                applyDefaults(props, asMap(nested), path);
                continue;
            }
            String joined = String.join(".", path);
            Map<String, Object> descriptor;
            if (props.get(joined) instanceof Map<?, ?> existing && !existing.isEmpty()) {
                descriptor = asMap(existing);
                if ("unknown".equals(descriptor.get("type"))) {
                    descriptor.put("type", typeOfValue(value));
                }
                descriptor.put("default", value);
                // asMap 返回副本，改完必须写回
                props.put(joined, descriptor);
            } else {
                descriptor = new LinkedHashMap<>();
                descriptor.put("path", path);
                descriptor.put("type", typeOfValue(value));
                descriptor.put("control", "unknown");
                descriptor.put("default", value);
                props.put(joined, descriptor);
            }
        }
    }

    private Map<String, Object> buildBinding(List<String> responseFields,
                                             List<Map<String, Object>> configFieldBindings) {
        if (responseFields.isEmpty() && configFieldBindings.isEmpty()) {
            return null;
        }
        Map<String, Object> dataSource = new LinkedHashMap<>();
        if (!responseFields.isEmpty()) {
            dataSource.put("fields", responseFields);
            dataSource.put("fieldSource", "contract.responseData");
        }
        if (!configFieldBindings.isEmpty()) {
            dataSource.put("config", configFieldBindings);
        }
        Map<String, Object> binding = new LinkedHashMap<>();
        binding.put("dataSource", dataSource);
        return binding;
    }

    /**
     * 事件 / 插槽在描述符里可能是数组（{value, name}）也可能是对象，统一成
     * {@code 名称 → 描述} 的 Map；没有就返回 null。
     */
    private Map<String, Object> normalizeNamedList(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                return null;
            }
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key != null) {
                    result.put(String.valueOf(key), value);
                }
            });
            return result;
        }
        if (raw instanceof Collection<?> list) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Object item : list) {
                Map<String, Object> entry = asMap(item);
                String name = firstNonBlank(text(entry.get("value")), text(entry.get("name")),
                        text(entry.get("key")));
                if (name == null) {
                    continue;
                }
                Map<String, Object> descriptor = new LinkedHashMap<>(entry);
                descriptor.remove("value");
                result.put(name, descriptor);
            }
            return result.isEmpty() ? null : result;
        }
        return null;
    }

    private List<String> pathOf(Map<String, Object> attr) {
        Object rawName = attr.get("name");
        List<String> path = new ArrayList<>();
        if (rawName instanceof Collection<?> names) {
            for (Object part : names) {
                String text = text(part);
                if (text != null) {
                    path.add(text);
                }
            }
        } else {
            String name = text(rawName);
            if (name != null) {
                path.add(name);
            } else {
                String key = text(attr.get("key"));
                if (key != null) {
                    path.add(key);
                }
            }
        }
        return path;
    }

    private List<Object> optionValues(Map<String, Object> attr) {
        List<Object> values = new ArrayList<>();
        for (Object option : asList(asMap(attr.get("props")).get("options"))) {
            Map<String, Object> item = asMap(option);
            if (item.containsKey("value")) {
                values.add(item.get("value"));
            }
        }
        return values;
    }

    private String typeOfControl(String control) {
        if (control == null) {
            return "unknown";
        }
        return CONTROL_TYPES.getOrDefault(control, "unknown");
    }

    /**
     * 用枚举值的真实类型纠正控件推断出的类型。
     * <p>
     * 只处理「全部枚举值同类」且与声明类型矛盾的确定情形：
     * 全数字但声明 string → integer；全布尔但声明 string → boolean。
     * 混类型（如 [1, "auto"]）不动 —— 那种情况说不清，交给校验器按原类型判。
     * <p>
     * 这是一处真实缺陷的修复：{@code Title.level} 的控件是 Input，
     * 派生时推断成 string，但候选取值是 [1..6] 数字，
     * 于是模型写整数被判错，产生了一批假的 PROP_TYPE 告警。
     */
    private void alignTypeWithEnum(Map<String, Object> descriptor, List<Object> options) {
        Object declared = descriptor.get("type");
        if (!"string".equals(declared)) {
            return;
        }
        boolean allNumber = options.stream().allMatch(item -> item instanceof Number);
        boolean allBoolean = options.stream().allMatch(item -> item instanceof Boolean);
        if (allNumber) {
            descriptor.put("type", "integer");
        } else if (allBoolean) {
            descriptor.put("type", "boolean");
        }
    }

    private String typeOfValue(Object value) {        if (value instanceof Boolean) {
            return "boolean";
        }
        if (value instanceof Number) {
            return "number";
        }
        if (value instanceof String) {
            return "string";
        }
        if (value instanceof Collection<?>) {
            return "array";
        }
        if (value instanceof Map<?, ?>) {
            return "object";
        }
        return "unknown";
    }

    private static List<Object> asList(Object raw) {
        if (raw instanceof Collection<?> collection) {
            return new ArrayList<>(collection);
        }
        return List.of();
    }

    private static Map<String, Object> asMap(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key != null) {
                    result.put(String.valueOf(key), value);
                }
            });
            return result;
        }
        return new LinkedHashMap<>();
    }

    private static String text(Object raw) {
        if (raw == null) {
            return null;
        }
        String value = String.valueOf(raw).trim();
        return value.isEmpty() ? null : value;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static void putIfText(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value);
        }
    }
}
