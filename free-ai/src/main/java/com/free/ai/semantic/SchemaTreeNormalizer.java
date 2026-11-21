package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 以 elementsMap 为准重建 elements 树，并按组件 childTypes 修正嵌套。
 * <p>
 * 模型经常只把根节点放进 elements，且可能把子组件挂到不允许的父级下；
 * 这里统一重建树、剔除 SearchForm 内置按钮、把非法子节点提升到最近的合法父级。
 */
@Component
public class SchemaTreeNormalizer {

    /** 平台契约：页面唯一根节点类型（与 PageSchemaValidator 一致） */
    private static final String ROOT_TYPE = "PageContainer";

    public List<String> normalize(JsonNode schema, JsonNode catalog) {
        List<String> warnings = new ArrayList<>();
        if (schema == null || !schema.isObject()) {
            return warnings;
        }
        JsonNode elementsMap = schema.get("elementsMap");
        if (elementsMap == null || !elementsMap.isObject() || elementsMap.isEmpty()) {
            return warnings;
        }
        moveTopLevelFields((ObjectNode) schema, (ObjectNode) elementsMap, warnings);
        normalizeCollections((ObjectNode) schema, warnings);
        pruneElementsMap((ObjectNode) schema, (ObjectNode) elementsMap, warnings);
        syncTreeElements(schema, (ObjectNode) elementsMap, warnings);
        ensurePageContainerRoot(schema, (ObjectNode) elementsMap, warnings);
        normalizeDictRefs((ObjectNode) elementsMap, (ObjectNode) schema, warnings);
        if (elementsMap.isEmpty()) {
            return warnings;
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
            return warnings;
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
            String buttonText = text(node.path("config").path("props"), "text");
            String buttonLabel = text(node.path("config").path("props"), "label");
            boolean builtin = "SearchForm".equals(typeById.get(parentId))
                    || "查询".equals(buttonText) || "重置".equals(buttonText)
                    || "查询".equals(buttonLabel) || "重置".equals(buttonLabel);
            if (builtin) {
                redundant.add(text(node, "id"));
            }
        }
        for (String id : redundant) {
            nodes.remove(id);
            ((ObjectNode) elementsMap).remove(id);
        }
        if (!redundant.isEmpty()) {
            warnings.add("已移除 SearchForm 内置的查询/重置按钮 " + redundant.size() + " 个");
        }
        if (nodes.isEmpty()) {
            return warnings;
        }

        // 按 childTypes 修正父级；非法子节点提升到最近的合法祖先，避免出现不存在的嵌套
        Map<String, Set<String>> allowedByType = childTypes(catalog);
        if (!allowedByType.isEmpty()) {
            fixChildTypes(nodes, allowedByType, warnings);
        }
        // fixChildTypes 可能插入新的 Tab 节点；必须同步写回 elementsMap
        for (ObjectNode node : nodes.values()) {
            String id = text(node, "id");
            if (StringUtils.hasText(id) && !elementsMap.has(id)) {
                ((ObjectNode) elementsMap).set(id, node);
            }
        }

        Map<String, List<ObjectNode>> children = new LinkedHashMap<>();
        List<ObjectNode> roots = new ArrayList<>();
        for (ObjectNode node : nodes.values()) {
            String id = text(node, "id");
            String parentId = text(node, "parentId");
            node.remove("children");
            node.putArray("elements");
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
            ArrayNode array = node.putArray("elements");
            for (ObjectNode child : list) {
                array.add(child);
            }
        }
        if (roots.isEmpty()) {
            // 兜底：所有 parentId 都成环时，全部作为根节点，避免循环序列化
            for (ObjectNode node : nodes.values()) {
                node.putArray("elements");
            }
            roots.addAll(nodes.values());
        }
        ArrayNode elements = ((ObjectNode) schema).putArray("elements");
        for (ObjectNode root : roots) {
            elements.add(root);
        }
        warnings.add("已按 elementsMap 重建 elements 树，请复核层级");
        return warnings;
    }

    private void fixChildTypes(Map<String, ObjectNode> nodes, Map<String, Set<String>> allowedByType,
                               List<String> warnings) {
        String pageRoot = null;
        for (ObjectNode node : nodes.values()) {
            if ("PageContainer".equals(text(node, "type"))) {
                pageRoot = text(node, "id");
                break;
            }
        }
        for (ObjectNode node : new ArrayList<>(nodes.values())) {
            String id = text(node, "id");
            String type = text(node, "type");
            String parentId = text(node, "parentId");
            if (!StringUtils.hasText(parentId) || parentId.equals(id)) {
                continue;
            }
            ObjectNode parent = nodes.get(parentId);
            if (parent == null) {
                node.put("parentId", "");
                warnings.add("元素 " + id + " 的父级不存在，已提升为根节点");
                continue;
            }
            String parentType = text(parent, "type");
            if ("Tabs".equals(parentType) && "TabPanelPage".equals(type)) {
                String tabId = findChildTab(nodes, parentId);
                if (tabId == null) {
                    tabId = createTab(nodes, parentId, node);
                }
                node.put("parentId", tabId);
                warnings.add("元素 " + id + " 直接挂在 Tabs 下，已自动补中间层 Tab（"
                        + tabId + "）");
                continue;
            }
            Set<String> allowed = allowedByType.get(parentType);
            if (allowed == null || allowed.contains(type)) {
                continue;
            }
            String candidate = parentId;
            String movedTo = null;
            int guard = 0;
            while (StringUtils.hasText(candidate) && guard++ < 20) {
                ObjectNode ancestor = nodes.get(candidate);
                if (ancestor == null) {
                    break;
                }
                Set<String> ancestorAllowed = allowedByType.get(text(ancestor, "type"));
                if (ancestorAllowed == null) {
                    break;
                }
                if (ancestorAllowed.contains(type)) {
                    movedTo = candidate;
                    break;
                }
                candidate = text(ancestor, "parentId");
            }
            if (movedTo == null && pageRoot != null) {
                Set<String> rootAllowed = allowedByType.get("PageContainer");
                if (rootAllowed != null && rootAllowed.contains(type) && !pageRoot.equals(id)) {
                    movedTo = pageRoot;
                }
            }
            if (movedTo != null) {
                node.put("parentId", movedTo);
                warnings.add("元素 " + id + "（" + type + "）不允许放在 "
                        + text(parent, "type") + " 下，已移动到 " + movedTo);
            } else {
                warnings.add("元素 " + id + "（" + type + "）找不到合法父级，请手工调整");
            }
        }
    }

    private Map<String, Set<String>> childTypes(JsonNode catalog) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        if (catalog == null || !catalog.isArray()) {
            return result;
        }
        for (JsonNode item : catalog) {
            String type = text(item, "type");
            if (!StringUtils.hasText(type)) {
                continue;
            }
            JsonNode childTypes = item.get("childTypes");
            if (childTypes == null || !childTypes.isArray()) {
                continue;
            }
            Set<String> allowed = new HashSet<>();
            for (JsonNode child : childTypes) {
                if (child.isTextual() && StringUtils.hasText(child.asText())
                        && !"__none__".equals(child.asText())) {
                    allowed.add(child.asText());
                }
            }
            result.put(type, allowed);
        }
        return result;
    }

    private String findChildTab(Map<String, ObjectNode> nodes, String tabsId) {
        for (ObjectNode node : nodes.values()) {
            if ("Tab".equals(text(node, "type")) && tabsId.equals(text(node, "parentId"))) {
                return text(node, "id");
            }
        }
        return null;
    }

    private String createTab(Map<String, ObjectNode> nodes, String tabsId, ObjectNode panel) {
        String title = text(panel.path("config").path("props"), "title");
        if (!StringUtils.hasText(title)) {
            title = text(panel, "name");
        }
        if (!StringUtils.hasText(title)) {
            title = "标签页";
        }
        String id = "Tab_auto_" + nodes.size();
        int guard = 0;
        while (nodes.containsKey(id) && guard++ < 100) {
            id = "Tab_auto_" + nodes.size() + "_" + guard;
        }
        ObjectNode tab = JsonNodeFactory.instance.objectNode();
        nodes.put(id, tab);
        tab.put("id", id);
        tab.put("type", "Tab");
        tab.put("name", title);
        tab.put("parentId", tabsId);
        ObjectNode config = tab.putObject("config");
        config.putObject("props").put("title", title);
        config.putObject("style");
        return id;
    }

    private void normalizeCollections(ObjectNode schema, List<String> warnings) {
        boolean changed = false;
        changed |= objectToArray(schema, "dicts");
        changed |= objectToArray(schema, "variables");
        JsonNode events = schema.get("events");
        if (events == null || events.isNull() || !events.isArray()) {
            schema.putArray("events");
            changed = true;
        }
        if (changed) {
            warnings.add("已将页面 dicts/variables/events 统一为数组，避免编辑器按数组读取失败");
        }
    }

    private boolean objectToArray(ObjectNode schema, String key) {
        JsonNode value = schema.get(key);
        if (value != null && value.isArray()) {
            return false;
        }
        ArrayNode array = schema.putArray(key);
        if (value != null && value.isObject()) {
            var fields = value.fields();
            while (fields.hasNext()) {
                array.add(fields.next().getValue().deepCopy());
            }
        }
        return true;
    }

    private void pruneElementsMap(ObjectNode schema, ObjectNode elementsMap,
                                  List<String> warnings) {
        List<String> remove = new ArrayList<>();
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if ("explanation".equals(key) || "warnings".equals(key)) {
                if (!schema.has(key)) {
                    schema.set(key, value.deepCopy());
                }
                remove.add(key);
                continue;
            }
            if (!(value instanceof ObjectNode node)) {
                remove.add(key);
                continue;
            }
            if (!StringUtils.hasText(text(node, "id"))) {
                node.put("id", key);
            }
            if (!StringUtils.hasText(text(node, "type"))) {
                remove.add(key);
            }
        }
        for (String key : remove) {
            elementsMap.remove(key);
        }
        if (!remove.isEmpty()) {
            warnings.add("已从 elementsMap 清理 " + remove.size() + " 个非元素字段");
        }
    }

    private void syncTreeElements(JsonNode schema, ObjectNode elementsMap, List<String> warnings) {
        JsonNode tree = schema.get("elements");
        if (tree == null || !tree.isArray()) {
            return;
        }
        int[] added = {0};
        for (JsonNode node : tree) {
            syncTreeNode(node, elementsMap, added);
        }
        if (added[0] > 0) {
            warnings.add("已将 " + added[0] + " 个 elements 树节点补进 elementsMap");
        }
    }

    private void syncTreeNode(JsonNode node, ObjectNode elementsMap, int[] added) {
        if (node == null || !node.isObject()) {
            return;
        }
        String id = text(node, "id");
        if (StringUtils.hasText(id) && StringUtils.hasText(text(node, "type"))
                && !elementsMap.has(id)) {
            elementsMap.set(id, node.deepCopy());
            added[0]++;
        }
        JsonNode children = node.get("elements");
        if (children == null || !children.isArray()) {
            children = node.get("children");
        }
        if (children != null && children.isArray()) {
            for (JsonNode child : children) {
                syncTreeNode(child, elementsMap, added);
            }
        }
    }

    /**
     * 平台契约：{@code elements} 只能是「一个 PageContainer 根」。
     * <p>
     * 实测模型在空模板下会自己造一个 {@code Div} 当根（Div 是布局容器，不是页面容器），
     * 而 Agent 的 plan → generate 路径稳定输出 PageContainer —— 两条路径因此分叉，
     * 评测与渲染都受影响。
     * <p>
     * 这里做**确定性修正**而不是只写进 prompt：要求模型遵守契约是概率性的，
     * 而这是纯结构搬运，零模型成本、100% 生效。具体规则：
     * <ul>
     *   <li>已经只有 1 个 PageContainer 根 → 不动；</li>
     *   <li>否则新建 PageContainer 根，把原有顶层元素全部挂到它下面。</li>
     * </ul>
     * 只在页面场景生效（本类只被页面场景调用），片段式 schema 不会走到这里。
     */
    private void ensurePageContainerRoot(JsonNode schema, ObjectNode elementsMap, List<String> warnings) {
        if (!(schema instanceof ObjectNode root)) {
            return;
        }
        JsonNode tree = root.get("elements");
        if (tree == null || !tree.isArray()) {
            return;
        }
        ArrayNode elements = (ArrayNode) tree;
        if (elements.isEmpty()) {
            return;
        }
        if (elements.size() == 1 && ROOT_TYPE.equals(text(elements.get(0), "type"))) {
            return;
        }

        // 情形一：已经有一个 PageContainer 在顶层，只是和别的元素并排（模型偶发的扁平输出）。
        // 此时把其余元素**收进它**，而不是再套一层 —— 少一层嵌套，也避免触发一轮昂贵的 repair。
        int containerIndex = -1;
        for (int index = 0; index < elements.size(); index++) {
            if (ROOT_TYPE.equals(text(elements.get(index), "type"))) {
                containerIndex = index;
                break;
            }
        }
        if (containerIndex >= 0) {
            nestSiblingsIntoContainer(elements, containerIndex, elementsMap, warnings);
            return;
        }

        String rootId = nextRootId(elementsMap);
        for (JsonNode node : elements) {
            String childId = text(node, "id");
            if (!StringUtils.hasText(childId)) {
                continue;
            }
            if (node instanceof ObjectNode child) {
                child.put("parentId", rootId);
            }
            JsonNode mapped = elementsMap.get(childId);
            if (mapped instanceof ObjectNode mappedNode) {
                mappedNode.put("parentId", rootId);
            }
        }

        // 保留原有顶层节点作为子节点；children 只引用 id + type，完整信息仍在 elementsMap
        ArrayNode children = JsonNodeFactory.instance.arrayNode();
        for (JsonNode node : elements) {
            String childId = text(node, "id");
            if (StringUtils.hasText(childId)) {
                children.add(node.deepCopy());
            }
        }

        ObjectNode newRoot = JsonNodeFactory.instance.objectNode();
        newRoot.put("id", rootId);
        newRoot.put("type", ROOT_TYPE);
        newRoot.set("children", JsonNodeFactory.instance.arrayNode());
        newRoot.set("elements", children);
        newRoot.set("config", JsonNodeFactory.instance.objectNode()
                .set("props", JsonNodeFactory.instance.objectNode()));

        elements.removeAll();
        elements.add(newRoot);
        if (elementsMap.get(rootId) == null) {
            elementsMap.set(rootId, newRoot.deepCopy());
        }
        warnings.add("已补齐页面根容器：原顶层 " + children.size() + " 个元素改为 PageContainer 的子节点");
    }

    /**
     * 把顶层的其它元素收进已存在的 PageContainer，使它成为唯一根。
     * <p>
     * 这一步替代了「让校验器报 SCHEMA_SHAPE → 触发 repair 重新生成」的路径：
     * 结构搬运是确定性的，重新生成既贵又可能再次出错。
     */
    private void nestSiblingsIntoContainer(ArrayNode elements, int containerIndex,
                                           ObjectNode elementsMap, List<String> warnings) {
        JsonNode containerNode = elements.get(containerIndex);
        String containerId = text(containerNode, "id");
        if (!StringUtils.hasText(containerId) || !(containerNode instanceof ObjectNode container)) {
            return;
        }
        JsonNode mappedContainer = elementsMap.get(containerId);
        ObjectNode containerInMap = mappedContainer instanceof ObjectNode node
                ? node : container;

        ArrayNode containerChildren = container.has("elements") && container.get("elements").isArray()
                ? (ArrayNode) container.get("elements")
                : JsonNodeFactory.instance.arrayNode();
        ArrayNode mapChildren = containerInMap.has("elements")
                && containerInMap.get("elements").isArray()
                ? (ArrayNode) containerInMap.get("elements")
                : JsonNodeFactory.instance.arrayNode();

        int moved = 0;
        List<JsonNode> keep = new ArrayList<>();
        for (int index = 0; index < elements.size(); index++) {
            if (index == containerIndex) {
                continue;
            }
            JsonNode node = elements.get(index);
            String childId = text(node, "id");
            if (!StringUtils.hasText(childId)) {
                continue;
            }
            if (node instanceof ObjectNode child) {
                child.put("parentId", containerId);
            }
            JsonNode mapped = elementsMap.get(childId);
            if (mapped instanceof ObjectNode mappedNode) {
                mappedNode.put("parentId", containerId);
            }
            containerChildren.add(node.deepCopy());
            mapChildren.add(node.deepCopy());
            moved++;
        }
        if (moved == 0) {
            return;
        }
        keep.add(container);
        container.set("elements", containerChildren);
        if (containerInMap != container) {
            containerInMap.set("elements", mapChildren);
        }
        elements.removeAll();
        elements.addAll(keep);
        warnings.add("已将 " + moved + " 个与 PageContainer 同级的顶层元素收进根容器");
    }

    /** 生成一个未被占用的根 id，避免和模型自造的 id 冲突 */
    private String nextRootId(ObjectNode elementsMap) {
        String base = "el_page_root";
        if (elementsMap.get(base) == null) {
            return base;
        }
        for (int index = 2; index < 1000; index++) {
            String candidate = base + "_" + index;
            if (elementsMap.get(candidate) == null) {
                return candidate;
            }
        }
        return base + "_" + System.nanoTime();
    }

    private void normalizeDictRefs(ObjectNode elementsMap, ObjectNode schema, List<String> warnings) {
        Set<String> known = new HashSet<>();
        JsonNode dicts = schema.get("dicts");
        if (dicts != null && dicts.isArray()) {
            for (JsonNode dict : dicts) {
                String type = text(dict, "dictType");
                if (!StringUtils.hasText(type)) {
                    type = text(dict, "code");
                }
                if (StringUtils.hasText(type)) {
                    known.add(type);
                }
            }
        }
        int removed = 0;
        var fields = elementsMap.fields();
        while (fields.hasNext()) {
            JsonNode value = fields.next().getValue();
            if (!(value instanceof ObjectNode element)
                    || !(element.get("config") instanceof ObjectNode config)
                    || !(config.get("api") instanceof ObjectNode api)) {
                continue;
            }
            String dictType = text(api, "dictType");
            if (StringUtils.hasText(dictType) && !known.contains(dictType)) {
                api.remove("dictType");
                removed++;
            }
        }
        if (removed > 0) {
            warnings.add("已移除 " + removed + " 个未定义字典引用，避免编辑器加载失败");
        }
    }

    private void moveTopLevelFields(ObjectNode schema, ObjectNode elementsMap,
                                    List<String> warnings) {
        List<String> moved = new ArrayList<>();
        for (String key : List.of("dicts", "variables", "apis", "events", "version", "config")) {
            if (!elementsMap.has(key)) {
                continue;
            }
            JsonNode value = elementsMap.get(key);
            if (!schema.has(key) || schema.get(key).isNull()
                    || (schema.get(key).isContainerNode() && schema.get(key).isEmpty())) {
                schema.set(key, value.deepCopy());
                moved.add(key);
            }
            elementsMap.remove(key);
        }
        if (!moved.isEmpty()) {
            warnings.add("已将 elementsMap 内的 " + String.join("/", moved) + " 移回页面顶层");
        }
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
}
