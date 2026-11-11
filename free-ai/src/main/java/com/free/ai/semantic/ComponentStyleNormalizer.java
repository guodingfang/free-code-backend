package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.knowledge.ComponentContractProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 按组件契约的 styleDefaults 补齐缺失样式。
 * <p>
 * 只补缺失/空值，不覆盖模型已经生成的样式；契约不包含的字段保持原样。
 */
@Component
@RequiredArgsConstructor
public class ComponentStyleNormalizer {

    private final ComponentContractProvider contractProvider;

    public List<String> apply(JsonNode schema) {
        List<String> warnings = new ArrayList<>();
        if (schema == null || !schema.isObject()) {
            return warnings;
        }
        JsonNode elementsMap = schema.get("elementsMap");
        if (elementsMap == null || !elementsMap.isObject()) {
            return warnings;
        }
        int filled = 0;
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            JsonNode value = fields.next().getValue();
            if (!(value instanceof ObjectNode element)) {
                continue;
            }
            String type = text(element, "type");
            if (!StringUtils.hasText(type)) {
                continue;
            }
            ComponentContractProvider.ComponentContract contract = contractProvider.get(type);
            if (contract == null || !contract.available()
                    || contract.styleDefaults() == null || !contract.styleDefaults().isObject()) {
                continue;
            }
            ObjectNode config = object(element, "config");
            ObjectNode style = object(config, "style");
            var defaults = contract.styleDefaults().fields();
            while (defaults.hasNext()) {
                var entry = defaults.next();
                JsonNode current = style.get(entry.getKey());
                if (current == null || current.isNull()
                        || (current.isContainerNode() && current.isEmpty())) {
                    style.set(entry.getKey(), entry.getValue().deepCopy());
                    filled++;
                }
            }
        }
        if (filled > 0) {
            warnings.add("已按组件契约补齐 " + filled + " 个缺失样式默认值");
        }
        return warnings;
    }

    private ObjectNode object(ObjectNode parent, String key) {
        JsonNode value = parent.get(key);
        if (value instanceof ObjectNode object) {
            return object;
        }
        return parent.putObject(key);
    }

    private String text(JsonNode node, String key) {
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? "" : value.asText("");
    }
}
