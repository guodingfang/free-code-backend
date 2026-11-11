package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaTreeNormalizerTest {

    @Test
    void insertsTabBetweenTabsAndPanel() {
        AiJson aiJson = new AiJson();
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageId", "1").put("pageName", "test");
        ObjectNode map = schema.putObject("elementsMap");

        ObjectNode root = element(aiJson, "PageContainer_root", "PageContainer", "");
        ObjectNode tabs = element(aiJson, "Tabs_1", "Tabs", "PageContainer_root");
        ObjectNode panel = element(aiJson, "TabPanelPage_1", "TabPanelPage", "Tabs_1");
        root.putArray("elements").add(tabs);
        tabs.putArray("elements").add(panel);
        map.set("PageContainer_root", root);
        map.set("Tabs_1", tabs);
        map.set("TabPanelPage_1", panel);
        schema.putArray("elements").add(root);

        ArrayNode catalog = aiJson.mapper().createArrayNode();
        catalog.add(catalogItem(aiJson, "PageContainer", "Tabs"));
        catalog.add(catalogItem(aiJson, "Tabs", "Tab"));

        List<String> warnings = new SchemaTreeNormalizer().normalize(schema, catalog);

        ObjectNode tab = null;
        var fields = schema.path("elementsMap").fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if ("Tab".equals(entry.getValue().path("type").asText())) {
                tab = (ObjectNode) entry.getValue();
                break;
            }
        }
        assertThat(tab).isNotNull();
        assertThat(tab.path("parentId").asText()).isEqualTo("Tabs_1");
        assertThat(schema.path("elementsMap").path("TabPanelPage_1").path("parentId").asText())
                .isEqualTo(tab.path("id").asText());
        assertThat(warnings).anyMatch(item -> item.contains("自动补中间层 Tab"));
    }

    private ObjectNode element(AiJson aiJson, String id, String type, String parentId) {
        ObjectNode element = aiJson.mapper().createObjectNode();
        element.put("id", id);
        element.put("type", type);
        element.put("parentId", parentId);
        ObjectNode config = element.putObject("config");
        config.putObject("props");
        config.putObject("style");
        return element;
    }

    private ObjectNode catalogItem(AiJson aiJson, String type, String... childTypes) {
        ObjectNode item = aiJson.mapper().createObjectNode();
        item.put("type", type);
        ArrayNode children = item.putArray("childTypes");
        for (String childType : childTypes) {
            children.add(childType);
        }
        return item;
    }
}
