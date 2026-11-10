package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按 elementsMap + parentId 重建 elements 树。
 * <p>
 * 模型经常只把根节点放进 elements，elementsMap 里却有一整套元素；
 * 校验会报 “elementsMap 中的元素未出现在 elements 树中”。这里以 elementsMap 为准重建，
 * 保留原有节点对象（config/children 会被重置）。
 */
@Component
public class SchemaTreeNormalizer {

    public boolean normalize(JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            return false;
        }
        JsonNode elementsMap = schema.get("elementsMap");
        if (elementsMap == null || !elementsMap.isObject() || elementsMap.isEmpty()) {
            return false;
        }
        Map<String, ObjectNode> nodes = new LinkedHashMap<>();
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (!(entry.getValue() instanceof ObjectNode node)) {
                continue;
            }
            String id = text(node, "id");
            if (!StringUtils.hasText(id)) {
                id = entry.getKey();
                node.put("id", id);
            }
            normalizeShape(node);
            nodes.put(id, node);
        }
        if (nodes.isEmpty()) {
            return false;
        }
        // SearchForm 自带查询/重置按钮；模型再生成 Button 会重复，直接剔除
        Map<String, String> typeById = new LinkedHashMap<>();
        for (ObjectNode node : nodes.values()) {
            typeById.put(text(node, "id"), text(node, "type"));
        }
        List<String> redundant = new ArrayList<>();
        for (ObjectNode node : nodes.values()) {
            if (!"Button".equals(text(node, "type"))) {
                continue;
            }
            String parentId = text(node, "parentId");
            if ("SearchForm".equals(typeById.get(parentId))) {
                redundant.add(text(node, "id"));
            }
        }
        for (String id : redundant) {
            nodes.remove(id);
            ((ObjectNode) elementsMap).remove(id);
        }
        if (nodes.isEmpty()) {
            return false;
        }
        Map<String, List<ObjectNode>> children = new LinkedHashMap<>();
        List<ObjectNode> roots = new ArrayList<>();
        for (ObjectNode node : nodes.values()) {
            String id = text(node, "id");
            String parentId = text(node, "parentId");
            node.putArray("children");
            if (StringUtils.hasText(parentId) && !parentId.equals(id) && nodes.containsKey(parentId)) {
                children.computeIfAbsent(parentId, k -> new ArrayList<>()).add(node);
            } else {
                roots.add(node);
            }
        }
        for (ObjectNode node : nodes.values()) {
            String id = text(node, "id");
            List<ObjectNode> list = children.get(id);
            if (list == null || list.isEmpty()) {
                continue;
            }
            ArrayNode array = node.putArray("children");
            for (ObjectNode child : list) {
                array.add(child);
            }
        }
        if (roots.isEmpty()) {
            // 兜底：所有 parentId 都成环时，全部作为根节点，避免 children 循环序列化
            for (ObjectNode node : nodes.values()) {
                node.putArray("children");
            }
            roots.addAll(nodes.values());
        }
        ArrayNode elements = ((ObjectNode) schema).putArray("elements");
        for (ObjectNode root : roots) {
            elements.add(root);
        }
        return true;
    }

    private void normalizeShape(ObjectNode element) {
        ObjectNode config = object(element, "config");
        JsonNode topProps = element.get("props");
        if (topProps instanceof ObjectNode source) {
            JsonNode existing = config.get("props");
            if (existing == null || existing.isNull()
                    || (existing.isObject() && existing.isEmpty())) {
                config.set("props", source.deepCopy());
            } else if (existing instanceof ObjectNode target) {
                mergeMissing(source, target);
            }
            element.remove("props");
        }
        JsonNode topApi = element.get("api");
        if (topApi instanceof ObjectNode source) {
            JsonNode existing = config.get("api");
            boolean empty = existing == null || existing.isNull()
                    || (existing.isObject() && existing.isEmpty())
                    || (!StringUtils.hasText(text(existing, "apiId"))
                    && !StringUtils.hasText(text(existing, "dictType")));
            if (empty) {
                config.set("api", source.deepCopy());
            } else if (existing instanceof ObjectNode target) {
                mergeMissing(source, target);
            }
            element.remove("api");
        }
    }

    private void mergeMissing(ObjectNode source, ObjectNode target) {
        var fields = source.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            JsonNode existing = target.get(entry.getKey());
            if (existing == null || existing.isNull()
                    || (existing.isValueNode() && !StringUtils.hasText(existing.asText()))
                    || (existing.isContainerNode() && existing.isEmpty())) {
                target.set(entry.getKey(), entry.getValue().deepCopy());
            }
        }
    }

    private ObjectNode object(ObjectNode parent, String key) {
        JsonNode value = parent.get(key);
        if (value instanceof ObjectNode node) {
            return node;
        }
        return parent.putObject(key);
    }

    private String text(JsonNode node, String field) {        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return StringUtils.hasText(text) ? text.trim() : null;
    }
}
