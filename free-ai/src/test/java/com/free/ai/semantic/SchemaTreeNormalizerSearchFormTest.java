package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SearchForm 去重按钮 / 事件迁移 / slots.extra 保留（山西 26 页训练 2026-12-23）。
 */
class SchemaTreeNormalizerSearchFormTest {

    private final AiJson aiJson = new AiJson();

    @Test
    void removesQueryResetButtonsAndMigratesOnClickActionsToSearchFormEvents() {
        ObjectNode schema = schema(aiJson);
        ObjectNode map = (ObjectNode) schema.get("elementsMap");
        ObjectNode root = element("root", "PageContainer", "");
        ObjectNode searchForm = element("sf", "SearchForm", "root");
        ObjectNode date = element("date", "DatePicker", "sf");
        ObjectNode queryButton = buttonWithClick("btn_q", "sf", "查询", "callApi");
        ObjectNode resetButton = buttonWithClick("btn_r", "sf", "重置", "resetVariable", "callApi");
        ObjectNode prevButton = buttonWithClick("btn_prev", "sf", "上一天", "setVariable", "callApi");
        map.set("root", root);
        map.set("sf", searchForm);
        map.set("date", date);
        map.set("btn_q", queryButton);
        map.set("btn_r", resetButton);
        map.set("btn_prev", prevButton);
        schema.putArray("elements").add(root);
        ArrayNode catalog = aiJson.mapper().createArrayNode();
        catalog.add(catalogItem("PageContainer", "SearchForm"));
        catalog.add(catalogItem("SearchForm", "DatePicker", "Button"));

        List<String> warnings = new SchemaTreeNormalizer().normalize(schema, catalog);

        assertThat(map.has("btn_q")).isFalse();
        assertThat(map.has("btn_r")).isFalse();
        // 业务按钮保留（上一天等不是查询/重置按钮）
        assertThat(map.has("btn_prev")).isTrue();

        JsonNode events = map.path("sf").path("config").path("events");
        assertThat(eventActions(events, "onSearch")).contains("callApi");
        assertThat(eventActions(events, "onReset")).contains("resetVariable", "callApi");

        // 业务按钮收进 extra 插槽，不占表单区
        JsonNode sfInTree = schema.path("elements").get(0).path("elements").get(0);
        assertThat(sfInTree.path("id").asText()).isEqualTo("sf");
        assertThat(childIds(sfInTree.path("elements"))).containsExactly("date");
        assertThat(sfInTree.path("slots").isArray()).isTrue();
        JsonNode extra = sfInTree.path("slots").get(0);
        assertThat(extra.path("name").asText()).isEqualTo("extra");
        assertThat(childIds(extra.path("elements"))).containsExactly("btn_prev");
        assertThat(warnings).anyMatch(w -> w.contains("已移除 SearchForm 内置的查询/重置按钮"));
    }

    @Test
    void keepsExistingSearchFormEventsWhenModelAlreadyWroteThem() {
        ObjectNode schema = schema(aiJson);
        ObjectNode map = (ObjectNode) schema.get("elementsMap");
        ObjectNode root = element("root", "PageContainer", "");
        ObjectNode searchForm = element("sf", "SearchForm", "root");
        ObjectNode config = (ObjectNode) searchForm.get("config");
        ArrayNode events = config.putArray("events");
        events.addObject().put("eventName", "onSearch")
                .putArray("actions").addObject().put("type", "refresh");
        events.addObject().put("eventName", "onReset")
                .putArray("actions").addObject().put("type", "callApi");
        ObjectNode queryButton = buttonWithClick("btn_q", "sf", "查询", "callApi");
        map.set("root", root);
        map.set("sf", searchForm);
        map.set("btn_q", queryButton);
        schema.putArray("elements").add(root);
        ArrayNode catalog = aiJson.mapper().createArrayNode();
        catalog.add(catalogItem("PageContainer", "SearchForm"));
        catalog.add(catalogItem("SearchForm", "Button"));

        new SchemaTreeNormalizer().normalize(schema, catalog);

        JsonNode resultEvents = map.path("sf").path("config").path("events");
        assertThat(resultEvents).hasSize(2);
        assertThat(eventActions(resultEvents, "onSearch")).containsExactly("refresh");
        assertThat(eventActions(resultEvents, "onReset")).containsExactly("callApi");
        assertThat(map.has("btn_q")).isFalse();
    }

    @Test
    void preservesSlotsFromTreeAndDoesNotDuplicateSlotButtonsInElements() {
        ObjectNode schema = schema(aiJson);
        ObjectNode map = (ObjectNode) schema.get("elementsMap");
        ObjectNode root = element("root", "PageContainer", "");
        ObjectNode searchForm = element("sf", "SearchForm", "root");
        ObjectNode date = element("date", "DatePicker", "sf");
        ObjectNode prevButton = buttonWithClick("btn_prev", "sf", "上一天", "setVariable", "callApi");
        map.set("root", root);
        map.set("sf", searchForm);
        map.set("date", date);
        map.set("btn_prev", prevButton);
        // 原始树里按钮在 slots.extra，不在 SearchForm 的 elements 下
        ObjectNode sfTree = searchForm.deepCopy();
        sfTree.putArray("elements").add(date.deepCopy());
        ObjectNode extra = sfTree.putArray("slots").addObject();
        extra.put("name", "extra");
        extra.putArray("elements").add(prevButton.deepCopy());
        root.putArray("elements").add(sfTree);
        schema.putArray("elements").add(root);
        ArrayNode catalog = aiJson.mapper().createArrayNode();
        catalog.add(catalogItem("PageContainer", "SearchForm"));
        catalog.add(catalogItem("SearchForm", "DatePicker", "Button"));

        new SchemaTreeNormalizer().normalize(schema, catalog);

        JsonNode sf = schema.path("elements").get(0).path("elements").get(0);
        assertThat(childIds(sf.path("elements"))).containsExactly("date");
        assertThat(sf.path("slots").isArray()).isTrue();
        assertThat(sf.path("slots").get(0).path("name").asText()).isEqualTo("extra");
        assertThat(childIds(sf.path("slots").get(0).path("elements"))).containsExactly("btn_prev");
        assertThat(map.has("btn_prev")).isTrue();
    }

    @Test
    void keepsBusinessButtonsThatAreNotQueryOrReset() {
        ObjectNode schema = schema(aiJson);
        ObjectNode map = (ObjectNode) schema.get("elementsMap");
        ObjectNode root = element("root", "PageContainer", "");
        ObjectNode searchForm = element("sf", "SearchForm", "root");
        ObjectNode compare = buttonWithClick("btn_cmp", "sf", "方案对比", "setVariable", "callApi");
        map.set("root", root);
        map.set("sf", searchForm);
        map.set("btn_cmp", compare);
        schema.putArray("elements").add(root);
        ArrayNode catalog = aiJson.mapper().createArrayNode();
        catalog.add(catalogItem("PageContainer", "SearchForm"));
        catalog.add(catalogItem("SearchForm", "Button"));

        new SchemaTreeNormalizer().normalize(schema, catalog);

        assertThat(map.has("btn_cmp")).isTrue();
        assertThat(schema.path("elements").get(0).path("elements").get(0)
                .path("slots").get(0).path("elements").get(0).path("id").asText())
                .isEqualTo("btn_cmp");
    }

    private ObjectNode schema(AiJson aiJson) {
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageName", "test");
        schema.putObject("elementsMap");
        return schema;
    }

    private ObjectNode element(String id, String type, String parentId) {
        ObjectNode element = aiJson.mapper().createObjectNode();
        element.put("id", id);
        element.put("type", type);
        element.put("parentId", parentId);
        ObjectNode config = element.putObject("config");
        config.putObject("props");
        return element;
    }

    /** Button 的 label 写在 props.label，onClick 里按给定 action 类型生成动作。 */
    private ObjectNode buttonWithClick(String id, String parentId, String label, String... actionTypes) {
        ObjectNode button = element(id, "Button", parentId);
        ((ObjectNode) button.get("config").get("props")).put("label", label);
        ArrayNode actions = ((ObjectNode) button.get("config")).putArray("events")
                .addObject().put("eventName", "onClick").putArray("actions");
        for (String actionType : actionTypes) {
            ObjectNode action = actions.addObject();
            action.put("type", actionType);
            action.putObject("params");
        }
        return button;
    }

    private ObjectNode catalogItem(String type, String... childTypes) {
        ObjectNode item = aiJson.mapper().createObjectNode();
        item.put("type", type);
        ArrayNode children = item.putArray("childTypes");
        for (String childType : childTypes) {
            children.add(childType);
        }
        return item;
    }

    private List<String> childIds(JsonNode elements) {
        List<String> ids = new java.util.ArrayList<>();
        if (elements != null && elements.isArray()) {
            elements.forEach(child -> ids.add(child.path("id").asText()));
        }
        return ids;
    }

    private List<String> eventActions(JsonNode events, String eventName) {
        List<String> types = new java.util.ArrayList<>();
        if (events != null && events.isArray()) {
            for (JsonNode event : events) {
                if (!eventName.equals(event.path("eventName").asText())) {
                    continue;
                }
                for (JsonNode action : event.path("actions")) {
                    types.add(action.path("type").asText());
                }
            }
        }
        return types;
    }
}
