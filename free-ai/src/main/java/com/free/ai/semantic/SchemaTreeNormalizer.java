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
import java.util.LinkedHashSet;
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
            // 模型偶尔只输出 elements 树、完全没有 elementsMap（或给了空对象）。
            // 以前这里直接返回，校验器随即报「缺少 elementsMap 对象」，整页作废；
            // 树本身是完整的，可以直接从树重建 elementsMap（确定性搬运，不让模型重来一遍）。
            ObjectNode rebuilt = elementsMapFromTree(schema);
            if (rebuilt == null) {
                return warnings;
            }
            ((ObjectNode) schema).set("elementsMap", rebuilt);
            elementsMap = rebuilt;
            warnings.add("已按 elements 树重建 elementsMap（" + rebuilt.size() + " 个元素）");
        }
        // 树里的 slots（SearchForm 的 extra 插槽）不在 elementsMap 里，重建树前先按节点 id 记下来
        Map<String, JsonNode> slotsById = captureSlots(schema);
        moveTopLevelFields((ObjectNode) schema, (ObjectNode) elementsMap, warnings);
        normalizeCollections((ObjectNode) schema, warnings);
        pruneElementsMap((ObjectNode) schema, (ObjectNode) elementsMap, warnings);
        syncTreeElements(schema, (ObjectNode) elementsMap, warnings);
        adoptTreeParents(schema, (ObjectNode) elementsMap, warnings);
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

        // SearchForm 自带「查询」「重置」按钮；模型若再生成同名 Button 则去重。
        // 不能删 SearchForm 下所有 Button：上一天/下一天/上月/当月/方案对比等业务按钮是合法的
        // （真实页面放在 slots.extra）。删除前先把 onClick 动作迁移到 SearchForm 的
        // onSearch / onReset，避免把查询/重置信道一起丢掉。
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
            String label = StringUtils.hasText(buttonText) ? buttonText : buttonLabel;
            boolean queryButton = "查询".equals(label);
            boolean resetButton = "重置".equals(label);
            if (!queryButton && !resetButton) {
                continue;
            }
            ObjectNode parent = nodes.get(parentId);
            if (parent != null && "SearchForm".equals(text(parent, "type"))) {
                migrateButtonEvents(parent, node, resetButton ? "onReset" : "onSearch");
            }
            redundant.add(text(node, "id"));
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

        // 标签页契约：Tabs > Tab > 内容。Tab 是运行期结构节点（不是注册组件，但必须保留）；
        // 早期版本会展开 Tab 层，导致页签内容与 Tabs 失去父子关系，这里不再这么做。

        // 按 childTypes 修正父级；非法子节点提升到最近的合法祖先，避免出现不存在的嵌套
        Map<String, Set<String>> allowedByType = childTypes(catalog);
        if (!allowedByType.isEmpty()) {
            fixChildTypes(nodes, allowedByType, warnings);
        }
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
        // 根节点兜底：已有 PageContainer 根时，其余无父节点的元素（如只在 elementsMap 里、
        // elements 树里没挂上的「孤儿」—— 模型常把搜索区的操作按钮漏在树外）收进 PageContainer。
        // 否则校验报「页面结构扁平」，会触发一轮整页重生成；结构搬运是确定性的，不该让模型重来。
        if (roots.size() > 1) {
            ObjectNode containerRoot = null;
            for (ObjectNode root : roots) {
                if (ROOT_TYPE.equals(text(root, "type"))) {
                    containerRoot = root;
                    break;
                }
            }
            String containerId = containerRoot == null ? null : text(containerRoot, "id");
            if (StringUtils.hasText(containerId)) {
                List<ObjectNode> adopted = new ArrayList<>();
                for (ObjectNode root : roots) {
                    if (root == containerRoot) {
                        continue;
                    }
                    root.put("parentId", containerId);
                    children.computeIfAbsent(containerId, k -> new ArrayList<>()).add(root);
                    adopted.add(root);
                }
                roots.removeAll(adopted);
                warnings.add("已将 " + adopted.size() + " 个未挂到 elements 树的元素收进 PageContainer");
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
        attachSlotsAndMoveExtraButtons(nodes, slotsById);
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

    /**
     * 用 elements 树重建 elementsMap：模型没有给 elementsMap（或给了空对象）时，
     * 树本身仍然可用。按树的嵌套关系写回 parentId，节点（含 slots 里的元素）都进 map。
     * 任何没有 id 的节点跳过 —— 它会由校验器报 ELEMENT_ID，按正常修复链路处理。
     */
    private ObjectNode elementsMapFromTree(JsonNode schema) {
        JsonNode tree = schema.get("elements");
        if (tree == null || !tree.isArray() || tree.isEmpty()) {
            return null;
        }
        ObjectNode map = JsonNodeFactory.instance.objectNode();
        collectTreeToMap(tree, null, map);
        return map.isEmpty() ? null : map;
    }

    private void collectTreeToMap(JsonNode nodes, String parentId, ObjectNode map) {
        if (nodes == null || !nodes.isArray()) {
            return;
        }
        for (JsonNode node : nodes) {
            if (node == null || !node.isObject()) {
                continue;
            }
            String id = text(node, "id");
            if (StringUtils.hasText(id) && !map.has(id)) {
                ObjectNode copy = ((ObjectNode) node).deepCopy();
                if (StringUtils.hasText(parentId)) {
                    copy.put("parentId", parentId);
                } else {
                    copy.remove("parentId");
                }
                map.set(id, copy);
                collectTreeToMap(node.get("elements"), id, map);
            }
            JsonNode slots = node.get("slots");
            if (slots != null && slots.isArray()) {
                for (JsonNode slot : slots) {
                    collectTreeToMap(slot == null ? null : slot.get("elements"), id, map);
                }
            }
        }
    }

    /**
     * 把原 elements 树里节点上挂的 slots（SearchForm 的 extra 插槽）按节点 id 记下来。
     * <p>
     * slots 不在 elementsMap 里，而重建树只认 elementsMap；不先记下来会在重建时整块丢掉。
     */
    private Map<String, JsonNode> captureSlots(JsonNode schema) {
        Map<String, JsonNode> slotsById = new LinkedHashMap<>();
        collectSlots(schema.get("elements"), slotsById);
        return slotsById;
    }

    private void collectSlots(JsonNode node, Map<String, JsonNode> slotsById) {
        if (node == null) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                collectSlots(child, slotsById);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        String id = text(node, "id");
        JsonNode slots = node.get("slots");
        if (StringUtils.hasText(id) && slots != null && slots.isArray() && !slots.isEmpty()) {
            slotsById.put(id, slots.deepCopy());
        }
        collectSlots(node.get("elements"), slotsById);
    }

    /**
     * 重建树后把 slots 接回去，并把 SearchForm 下剩余的 Button 收进 extra 插槽：
     * <ul>
     *   <li>真实页面把「上一天 / 下一天 / 上月 / 当月 / 方案对比」等操作按钮放在
     *       {@code SearchForm.slots[{name:"extra"}].elements}，不占表单区；</li>
     *   <li>模型若把这类按钮直接挂在 SearchForm 的子节点里，同样收进 extra 插槽；</li>
     *   <li>已经在 slots 里的元素从 elements 子节点中移除，避免同一元素被渲染两次。</li>
     * </ul>
     */
    private void attachSlotsAndMoveExtraButtons(Map<String, ObjectNode> nodes,
                                                Map<String, JsonNode> slotsById) {
        for (ObjectNode node : nodes.values()) {
            String id = text(node, "id");
            JsonNode captured = slotsById.get(id);
            boolean searchForm = "SearchForm".equals(text(node, "type"));
            if (captured == null && !searchForm) {
                continue;
            }
            // 插槽必须有名字（如 extra）：模型偶尔造出没有 name 的插槽（实测把交易单元 SideList
            // 和右侧 Div 塞进 name=null 的槽里）。这类槽渲染端不认识；里面的元素已经按 parentId
            // 进入树，保留它会变成「同时挂在树上和槽里」，校验报元素 id 重复。
            ArrayNode slots = JsonNodeFactory.instance.arrayNode();
            if (captured != null && captured.isArray()) {
                for (JsonNode slot : captured) {
                    if (slot instanceof ObjectNode slotObject
                            && StringUtils.hasText(text(slotObject, "name"))) {
                        slots.add(slotObject.deepCopy());
                    }
                }
            }
            ObjectNode extraSlot = null;
            Set<String> allSlotIds = new LinkedHashSet<>();
            for (JsonNode slot : slots) {
                JsonNode slotElements = slot.get("elements");
                if (slotElements != null && slotElements.isArray()) {
                    for (JsonNode element : slotElements) {
                        String elementId = text(element, "id");
                        if (StringUtils.hasText(elementId)) {
                            allSlotIds.add(elementId);
                        }
                    }
                }
                if ("extra".equals(text(slot, "name")) && slot instanceof ObjectNode slotObject) {
                    extraSlot = slotObject;
                }
            }
            if (searchForm && extraSlot == null) {
                extraSlot = JsonNodeFactory.instance.objectNode();
                extraSlot.put("name", "extra");
                extraSlot.putArray("elements");
                slots.add(extraSlot);
            }
            ArrayNode children = node.get("elements") instanceof ArrayNode array ? array : null;
            if (children != null) {
                ArrayNode kept = JsonNodeFactory.instance.arrayNode();
                for (JsonNode child : children) {
                    String childId = text(child, "id");
                    if (StringUtils.hasText(childId) && allSlotIds.contains(childId)) {
                        continue;
                    }
                    boolean extraButton = searchForm && extraSlot != null
                            && "Button".equals(text(child, "type"));
                    if (extraButton) {
                        ArrayNode extraElements = (ArrayNode) extraSlot.get("elements");
                        boolean exists = false;
                        for (JsonNode existing : extraElements) {
                            if (StringUtils.hasText(childId) && childId.equals(text(existing, "id"))) {
                                exists = true;
                                break;
                            }
                        }
                        if (!exists) {
                            extraElements.add(child.deepCopy());
                        }
                        continue;
                    }
                    kept.add(child);
                }
                node.set("elements", kept);
            }
            if (!slots.isEmpty()) {
                node.set("slots", slots);
            }
        }
    }

    /**
     * 把 SearchForm 下重复按钮的 onClick 动作迁移成 SearchForm 的 onSearch / onReset。
     * 只在目标事件缺失（或 actions 为空）时补上，不覆盖模型已经写好的事件。
     */
    private void migrateButtonEvents(ObjectNode searchForm, ObjectNode button, String eventName) {
        JsonNode buttonEvents = button.path("config").path("events");
        for (JsonNode event : eventNodes(buttonEvents)) {
            if (!"onClick".equals(text(event, "eventName"))) {
                continue;
            }
            JsonNode actions = event.get("actions");
            if (actions != null && actions.isArray() && !actions.isEmpty()) {
                ensureSearchFormEvent(searchForm, eventName, actions);
            }
        }
    }

    private List<JsonNode> eventNodes(JsonNode events) {
        List<JsonNode> result = new ArrayList<>();
        if (events == null) {
            return result;
        }
        if (events.isArray()) {
            for (JsonNode event : events) {
                if (event.isObject()) {
                    result.add(event);
                }
            }
        } else if (events.isObject()) {
            result.add(events);
        }
        return result;
    }

    private void ensureSearchFormEvent(ObjectNode searchForm, String eventName, JsonNode actions) {
        ObjectNode config = object(searchForm, "config");
        ArrayNode events;
        JsonNode current = config.get("events");
        if (current instanceof ArrayNode array) {
            events = array;
        } else if (current != null && current.isObject()) {
            events = JsonNodeFactory.instance.arrayNode();
            events.add(current);
            config.set("events", events);
        } else {
            events = config.putArray("events");
        }
        for (JsonNode event : events) {
            if (!eventName.equals(text(event, "eventName"))) {
                continue;
            }
            JsonNode existing = event.get("actions");
            if (existing == null || (existing.isArray() && existing.isEmpty())) {
                ((ObjectNode) event).set("actions", actions.deepCopy());
            }
            return;
        }
        ObjectNode event = events.addObject();
        event.put("nickName", "onSearch".equals(eventName) ? "查询事件" : "重置事件");
        event.put("eventName", eventName);
        event.set("actions", actions.deepCopy());
    }

    private void fixChildTypes(Map<String, ObjectNode> nodes, Map<String, Set<String>> allowedByType,
                               List<String> warnings) {
        // 先做「唯一合法父级」的兄弟归位：模型扁平输出时 TabPanelPage 会和
        // Tabs 平级，这一步能确定性修好，不必落到下面的"找不到合法父级"。
        adoptSoleParentSiblings(nodes, allowedByType, warnings);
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

    /**
     * 把「唯一合法父级」类型的兄弟节点提为父级。
     * <p>
     * 适用场景（实测模型扁平输出）：{@code PageContainer} 下同时平放着
     * {@code Tabs}、{@code Tab}、{@code TabPanelPage}。契约规定
     * {@code Tab} 只能属于 {@code Tabs}、{@code TabPanelPage} 只能属于 {@code Tab}，
     * 所以「挂到同级那个父类型节点下」是**唯一**合法解释，不需要猜。
     * <p>
     * 配对规则按父节点数量区分：
     * <ul>
     *   <li>同组只有一个父类型节点（一个 {@code Tabs} 下多个 {@code Tab}）→ 全部挂过去；</li>
     *   <li>有多个（两个 {@code Tab} 对应两个 {@code TabPanelPage}）→ 按文档顺序一一配对，
     *       扁平化输出保留了阅读顺序，连续的 Tab + TabPanelPage 本来就是一拍的。</li>
     * </ul>
     * 需要迭代：先把 {@code TabPanelPage} 挂到 {@code Tab}，再把 {@code Tab} 挂到 {@code Tabs}，
     * 每一轮按当前 parentId 重新分组。
     */
    private void adoptSoleParentSiblings(Map<String, ObjectNode> nodes,
                                         Map<String, Set<String>> allowedByType,
                                         List<String> warnings) {
        Map<String, String> soleParent = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : allowedByType.entrySet()) {
            for (String child : entry.getValue()) {
                soleParent.merge(child, entry.getKey(),
                        (first, second) -> first.equals(second) ? first : "__ambiguous__");
            }
        }
        for (int pass = 0; pass < 4; pass++) {
            boolean changed = false;
            // 按 parentId 分组，保持插入（文档）顺序
            Map<String, List<ObjectNode>> byParent = new LinkedHashMap<>();
            for (ObjectNode node : nodes.values()) {
                byParent.computeIfAbsent(text(node, "parentId"), k -> new ArrayList<>()).add(node);
            }
            for (Map.Entry<String, List<ObjectNode>> group : byParent.entrySet()) {
                if (!StringUtils.hasText(group.getKey()) || group.getValue().size() < 2) {
                    continue;
                }
                for (Map.Entry<String, String> rule : soleParent.entrySet()) {
                    String childType = rule.getKey();
                    String parentType = rule.getValue();
                    if ("__ambiguous__".equals(parentType) || childType.equals(parentType)) {
                        continue;
                    }
                    List<ObjectNode> parents = new ArrayList<>();
                    List<ObjectNode> children = new ArrayList<>();
                    for (ObjectNode node : group.getValue()) {
                        String type = text(node, "type");
                        if (parentType.equals(type)) {
                            parents.add(node);
                        } else if (childType.equals(type)) {
                            children.add(node);
                        }
                    }
                    if (parents.isEmpty() || children.isEmpty()) {
                        continue;
                    }
                    for (int index = 0; index < children.size(); index++) {
                        ObjectNode child = children.get(index);
                        ObjectNode target = parents.size() == 1
                                ? parents.get(0)
                                : parents.get(Math.min(index, parents.size() - 1));
                        String targetId = text(target, "id");
                        if (targetId.equals(text(child, "parentId"))) {
                            continue;
                        }
                        child.put("parentId", targetId);
                        warnings.add("元素 " + text(child, "id") + "（" + childType
                                + "）只能放在 " + parentType + " 下，已移动到 " + targetId);
                        changed = true;
                    }
                }
            }
            if (!changed) {
                return;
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

    /**
     * 用 {@code elements} 树的嵌套关系纠正 {@code elementsMap} 里的 parentId。
     * <p>
     * 为什么树优先：渲染实际用的是树，而模型经常给出「树嵌套正确、map 的 parentId
     * 一律指向根」的输出。归一化末尾会从 map 重建树，若不以树为准，
     * 等于把模型写对的层级亲手摧毁（实测 G10 整页被摊平）。
     * <p>
     * 只纠正「树里明确挂在某个父级下」的节点：树顶层的节点保留 map 里的 parentId ——
     * 那正是「树写平了但 map 是对的」这种情况的唯一线索。
     */
    private void adoptTreeParents(JsonNode schema, ObjectNode elementsMap, List<String> warnings) {
        JsonNode tree = schema.get("elements");
        if (tree == null || !tree.isArray()) {
            return;
        }
        int[] fixed = {0};
        for (JsonNode node : tree) {
            adoptTreeParent(node, null, elementsMap, fixed);
        }
        if (fixed[0] > 0) {
            warnings.add("已按 elements 树的嵌套关系纠正 " + fixed[0] + " 个元素的 parentId");
        }
    }

    private void adoptTreeParent(JsonNode node, String parentId, ObjectNode elementsMap, int[] fixed) {
        if (node == null || !node.isObject()) {
            return;
        }
        String id = text(node, "id");
        if (StringUtils.hasText(id) && StringUtils.hasText(parentId)) {
            if (node instanceof ObjectNode self) {
                self.put("parentId", parentId);
            }
            JsonNode mapped = elementsMap.get(id);
            if (mapped instanceof ObjectNode mappedNode) {
                if (!parentId.equals(text(mappedNode, "parentId"))) {
                    fixed[0]++;
                }
                mappedNode.put("parentId", parentId);
            }
        }
        if (!StringUtils.hasText(id)) {
            return;
        }
        for (JsonNode child : node.path("elements")) {
            adoptTreeParent(child, id, elementsMap, fixed);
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
        // SearchForm 的操作按钮在 slots（例如 extra）里，同样要进 elementsMap，
        // 否则重建树时只剩 elementsMap 里的节点，slots 里的按钮会整块消失。
        JsonNode slots = node.get("slots");
        if (slots != null && slots.isArray()) {
            for (JsonNode slot : slots) {
                JsonNode slotElements = slot.get("elements");
                if (slotElements == null || !slotElements.isArray()) {
                    continue;
                }
                for (JsonNode child : slotElements) {
                    if (!child.isObject()) {
                        continue;
                    }
                    String childId = text(child, "id");
                    if (StringUtils.hasText(childId) && !elementsMap.has(childId)) {
                        ObjectNode copy = child.deepCopy();
                        if (!StringUtils.hasText(text(copy, "parentId"))
                                && StringUtils.hasText(id)) {
                            copy.put("parentId", id);
                        }
                        elementsMap.set(childId, copy);
                        added[0]++;
                    }
                    syncTreeNode(child, elementsMap, added);
                }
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
        keep.add(container);
        for (int index = 0; index < elements.size(); index++) {
            if (index == containerIndex) {
                continue;
            }
            JsonNode node = elements.get(index);
            String childId = text(node, "id");
            if (!StringUtils.hasText(childId)) {
                continue;
            }
            // 已经有自己父级的节点不能收：它可能本来就是对的
            // （实测「树是平的、map 里 Select 正确指向 SearchForm」，无条件收进根会把
            //  Select 从 SearchForm 下拽出来，页面结构因此散掉）。
            if (hasOtherValidParent(node, childId, containerId, elementsMap)) {
                keep.add(node);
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
        container.set("elements", containerChildren);
        if (containerInMap != container) {
            containerInMap.set("elements", mapChildren);
        }
        elements.removeAll();
        elements.addAll(keep);
        warnings.add("已将 " + moved + " 个与 PageContainer 同级的顶层元素收进根容器");
    }

    /**
     * 该节点是否已经挂在一个「不是当前根容器」的合法父级下。
     * <p>
     * 树节点上没有 parentId 时回落到 elementsMap 里的值 —— 模型常见的情况是
     * 树写平了但 map 的 parentId 是对的，此时 map 是唯一线索，不能用它当"没有父级"。
     */
    private boolean hasOtherValidParent(JsonNode node, String childId, String containerId,
                                        ObjectNode elementsMap) {
        String parentId = text(node, "parentId");
        if (!StringUtils.hasText(parentId)) {
            JsonNode mapped = elementsMap.get(childId);
            if (mapped != null) {
                parentId = text(mapped, "parentId");
            }
        }
        return StringUtils.hasText(parentId)
                && !parentId.equals(childId)
                && !parentId.equals(containerId)
                && elementsMap.has(parentId);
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
        // 模型偶尔把 elementsMap 误写在某个元素节点里（实测 2026-12-24 晋E8 现货交易决策），
        // 元素上不该有这份字段，留着只会让重建后的元素带着一份过期的旧映射。
        element.remove("elementsMap");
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
