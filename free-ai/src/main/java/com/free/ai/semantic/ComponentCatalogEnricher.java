package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.knowledge.ComponentContractProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 给组件目录补上「真实 prop 名」和「可绑定字段」。
 * <p>
 * 组件目录原本只有 type/name/group/desc/useWhen/childTypes，模型不知道 DataCard 的 prop 是
 * {@code dataList/dataField} 而不是 {@code title/value}，也不知道哪些 prop 支持数据绑定。
 * 这里按类型读取 free-knowledge 派生的契约，只注入 prop 名与 binding 标记，不注入完整契约。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ComponentCatalogEnricher {

    private final ComponentContractProvider contractProvider;

    public void enrich(JsonNode catalog) {
        if (catalog == null || !catalog.isArray()) {
            return;
        }
        for (JsonNode item : catalog) {
            if (!(item instanceof ObjectNode node)) {
                continue;
            }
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
                var fields = props.fields();
                while (fields.hasNext()) {
                    var entry = fields.next();
                    names.add(entry.getKey());
                    if (entry.getValue().path("binding").asBoolean(false)) {
                        bindingProps.add(entry.getKey());
                    }
                }
            } catch (RuntimeException e) {
                log.debug("组件契约补全失败: type={}, error={}", type, e.getMessage());
            }
        }
    }
}
