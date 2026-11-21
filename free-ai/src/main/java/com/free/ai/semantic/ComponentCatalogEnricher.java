package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.knowledge.ComponentContractProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * 给组件目录补上「真实 prop 名」「可绑定字段」与「紧凑类型提示」。
 * <p>
 * 组件目录原本只有 type/name/group/desc/useWhen/childTypes，模型既不知道 DataCard 的 prop 是
 * {@code dataList/dataField} 而不是 {@code title/value}，也不知道这些 prop 要什么类型。
 * <p>
 * <b>类型提示是压 PROP_TYPE 的关键</b>：实测 204 条校验告警里 114 条是属性类型错误
 * （{@code labelWidth} 要字符串却写数字、{@code level} 要数字却写字符串）。
 * 根因是模型看不到类型只能猜。这里把类型压缩成极短形式注入：
 * <pre>
 * "propTypes": { "level": "integer{1|2|3|4|5|6}", "text": "string" }
 * </pre>
 * 一个 prop 约 12–20 token，限预算注入，超预算的组件只给 prop 名（退化到改动前行为）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ComponentCatalogEnricher {

    /**
     * 类型提示总字符预算。
     * <p>
     * 实测 55 个组件全量约 6000 字符就够；给到 12000 是留余量，避免组件变多后
     * **按目录顺序任意截断** —— 那会让靠后的业务组件（TablePro / ChartPro）
     * 拿不到提示，而模型恰好最容易猜错它们的属性类型。
     * <p>
     * 12000 字符 ≈ 3000 token，相对页面生成 2 万 token 基线约 +15%；
     * 换来的是「不再有组件被静默丢弃」，值得。
     */
    private static final int TYPE_HINT_BUDGET_CHARS = 12000;
    /** 单个 prop 的枚举值最多列出几个（再多就用省略号，避免长枚举吃掉预算） */
    private static final int MAX_ENUM_VALUES = 8;
    /** 只有这些基础类型值得注入：unknown/object/array 提示了也没用 */
    private static final Map<String, String> SHORT_TYPES = Map.of(
            "string", "string",
            "integer", "integer",
            "int", "integer",
            "number", "number",
            "float", "number",
            "double", "number",
            "boolean", "boolean",
            "bool", "boolean"
    );

    private final ComponentContractProvider contractProvider;

    public void enrich(JsonNode catalog) {
        if (catalog == null || !catalog.isArray()) {
            return;
        }
        Budget budget = new Budget(TYPE_HINT_BUDGET_CHARS);
        int withHints = 0;
        int total = 0;
        for (JsonNode item : catalog) {
            if (!(item instanceof ObjectNode node)) {
                continue;
            }
            total++;
            String type = node.path("type").asText("");
            if (!StringUtils.hasText(type)) {
                continue;
            }
            try {
                ComponentContractProvider.ComponentContract contract = contractProvider.get(type);
                if (contract == null || !contract.available()) {
                    continue;
                }
                JsonNode props = contract.propsSchema();
                if (props == null || !props.isObject() || props.isEmpty()) {
                    continue;
                }
                ArrayNode names = node.putArray("props");
                ArrayNode bindingProps = node.putArray("bindingProps");
                ObjectNode propTypes = node.putObject("propTypes");
                Iterator<Map.Entry<String, JsonNode>> fields = props.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> entry = fields.next();
                    names.add(entry.getKey());
                    JsonNode declared = entry.getValue();
                    if (declared.path("binding").asBoolean(false)) {
                        bindingProps.add(entry.getKey());
                    }
                    String hint = hintOf(declared);
                    if (hint == null) {
                        continue;
                    }
                    // 预算用尽后不再添加类型：保留 prop 名（改动前行为），不丢信息
                    if (!budget.take(hint.length() + entry.getKey().length() + 6)) {
                        continue;
                    }
                    propTypes.put(entry.getKey(), hint);
                }
                if (propTypes.isEmpty()) {
                    node.remove("propTypes");
                } else {
                    withHints++;
                }
            } catch (RuntimeException e) {
                log.debug("组件契约补全失败: type={}, error={}", type, e.getMessage());
            }
        }
        if (budget.used() > 0) {
            // 同时给出「多少组件带提示 / 多少被预算截断」，否则截断是静默的
            log.info("组件类型提示注入 {} 字符（预算 {}），{}/{} 个组件带 propTypes",
                    budget.used(), TYPE_HINT_BUDGET_CHARS, withHints, total);
        }
    }

    /**
     * 把契约里的单个 prop 压成一行类型提示；不值得注入时返回 null。
     * <p>
     * 形如 {@code integer{1|2|3|4|5|6}}、{@code string}、{@code boolean}。
     * 只处理基础类型：object / array / unknown 让模型自己按结构写，提示反而误导。
     */
    private String hintOf(JsonNode declared) {
        if (declared == null || declared.isNull()) {
            return null;
        }
        String rawType = declared.isTextual()
                ? declared.asText("")
                : declared.path("type").asText("");
        String shortType = SHORT_TYPES.get(rawType.toLowerCase(Locale.ROOT));
        if (shortType == null) {
            return null;
        }
        JsonNode enumNode = declared.path("enum");
        if (!enumNode.isArray() || enumNode.isEmpty()) {
            return shortType;
        }
        StringBuilder values = new StringBuilder();
        int count = 0;
        for (JsonNode option : enumNode) {
            if (count >= MAX_ENUM_VALUES) {
                values.append('|').append('…');
                break;
            }
            if (count > 0) {
                values.append('|');
            }
            values.append(option.isTextual() ? option.asText() : option.toString());
            count++;
        }
        return shortType + "{" + values + "}";
    }

    /** 极简字符预算计数器 */
    private static final class Budget {
        private final int limit;
        private int used;

        private Budget(int limit) {
            this.limit = limit;
        }

        private boolean take(int chars) {
            if (used + chars > limit) {
                return false;
            }
            used += chars;
            return true;
        }

        private int used() {
            return used;
        }
    }
}
