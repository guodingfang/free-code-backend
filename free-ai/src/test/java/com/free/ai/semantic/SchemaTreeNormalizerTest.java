package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaTreeNormalizerTest {

    /**
     * 扁平/旧结构里的 {@code Tab} 中间层必须被展开。
     * <p>
     * 这条测试原来断言的是相反行为（「自动补 Tab」），那是个方向性错误：平台注册表里
     * 只有 {@code Tabs} 和 {@code TabPanelPage}，没有 {@code Tab} 组件。
     * 补出来的 {@code Tab} 让校验全绿，但编辑器渲染不出标签页内容 ——
     * 实测同一份 schema 去掉这一层后 canvas 从 0 变 2。所以现在反过来：
     * 遇到 {@code Tab} 就展开，面板直接挂到 {@code Tabs} 下。
     */
    @Test
    void unwrapsLegacyTabBetweenTabsAndPanel() {
        AiJson aiJson = new AiJson();
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageId", "1").put("pageName", "test");
        ObjectNode map = schema.putObject("elementsMap");

        ObjectNode root = element(aiJson, "PageContainer_root", "PageContainer", "");
        ObjectNode tabs = element(aiJson, "Tabs_1", "Tabs", "PageContainer_root");
        ObjectNode tab = element(aiJson, "Tab_1", "Tab", "Tabs_1");
        ObjectNode panel = element(aiJson, "TabPanelPage_1", "TabPanelPage", "Tab_1");
        root.putArray("elements").add(tabs);
        tabs.putArray("elements").add(tab);
        tab.putArray("elements").add(panel);
        map.set("PageContainer_root", root);
        map.set("Tabs_1", tabs);
        map.set("Tab_1", tab);
        map.set("TabPanelPage_1", panel);
        schema.putArray("elements").add(root);

        ArrayNode catalog = aiJson.mapper().createArrayNode();
        catalog.add(catalogItem(aiJson, "PageContainer", "Tabs"));
        catalog.add(catalogItem(aiJson, "Tabs", "TabPanelPage"));

        List<String> warnings = new SchemaTreeNormalizer().normalize(schema, catalog);

        assertThat(schema.path("elementsMap").has("Tab_1")).isFalse();
        assertThat(schema.path("elementsMap").path("TabPanelPage_1").path("parentId").asText())
                .isEqualTo("Tabs_1");
        assertThat(warnings).anyMatch(item -> item.contains("已展开 Tab 中间层"));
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
