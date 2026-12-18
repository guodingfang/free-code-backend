package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 标签页结构的确定性归位。
 * <p>
 * 平台契约是 {@code Tabs > Tab > 内容}：{@code Tab} 是运行期结构节点（pg_component
 * 没有对应行，但 {@code Tabs.childTypes} 明确允许 Tab），必须保留，不能展开删除。
 * <p>
 * 迁移页（新能源-陕西）的 E4/E6 页面就是 {@code Tabs > Tab > 内容}，E7 在 Tab 下还有
 * {@code TabPanelPage}；生成侧与参考页都按这个结构对齐。
 */
class SchemaTreeNormalizerFlatTabsTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaTreeNormalizer normalizer = new SchemaTreeNormalizer();

    /** 最小组件目录：只声明本用例关心的父子关系（与真实目录一致，不登记 Tab 组件） */
    private JsonNode catalog() throws Exception {
        return mapper.readTree("""
                [
                  {"type": "PageContainer", "childTypes": ["SearchForm", "Tabs", "TabPanelPage", "TablePro", "Div"]},
                  {"type": "SearchForm", "childTypes": ["Select", "DatePickerRange"]},
                  {"type": "Tabs", "childTypes": ["Tab"]},
                  {"type": "TabPanelPage", "childTypes": ["ChartPro", "TablePro"]},
                  {"type": "ChartPro", "childTypes": []},
                  {"type": "TablePro", "childTypes": []},
                  {"type": "Div", "childTypes": ["ChartPro", "TablePro"]}
                ]
                """);
    }

    private JsonNode find(JsonNode node, String id) {
        if (id.equals(node.path("id").asText())) {
            return node;
        }
        for (JsonNode child : node.path("elements")) {
            JsonNode found = find(child, id);
            if (!found.isMissingNode()) {
                return found;
            }
        }
        return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
    }

    private List<String> childrenOf(JsonNode root, String id) {
        JsonNode node = find(root, id);
        List<String> ids = new ArrayList<>();
        if (node.isMissingNode()) {
            return ids;
        }
        for (JsonNode child : node.path("elements")) {
            ids.add(child.path("id").asText());
        }
        return ids;
    }

    private JsonNode root(JsonNode schema) {
        JsonNode elements = schema.get("elements");
        assertEquals(1, elements.size(), "顶层必须只有一个根");
        return elements.get(0);
    }

    @Test
    void movesFlatTabUnderSiblingTabs() throws Exception {
        // 扁平：Tabs 与 Tab 都挂在根下（Tab 下已有内容）
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer"},
                    {"id": "tabs", "type": "Tabs"},
                    {"id": "tab1", "type": "Tab"}
                  ],
                  "elementsMap": {
                    "root":   {"id": "root",   "type": "PageContainer"},
                    "tabs":   {"id": "tabs",   "type": "Tabs", "parentId": "root"},
                    "tab1":   {"id": "tab1",   "type": "Tab",  "parentId": "root"},
                    "chart1": {"id": "chart1", "type": "ChartPro", "parentId": "tab1"}
                  }
                }
                """);

        normalizer.normalize(schema, catalog());
        JsonNode tree = root(schema);

        assertEquals(List.of("tabs"), childrenOf(tree, "root"));
        assertEquals(List.of("tab1"), childrenOf(tree, "tabs"),
                "扁平 Tab 必须挂到 Tabs 下（Tabs 的子节点只能是 Tab）");
        assertEquals("tabs", schema.path("elementsMap").path("tab1").path("parentId").asText());
        assertFalse(find(tree, "chart1").isMissingNode(), "Tab 里的内容不能丢");
    }

    @Test
    void keepsTabWithDirectContent() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer", "elements": [
                      {"id": "tabs", "type": "Tabs", "elements": [
                        {"id": "tab1", "type": "Tab", "elements": [
                          {"id": "chart1", "type": "ChartPro"},
                          {"id": "table1", "type": "TablePro"}
                        ]}
                      ]}
                    ]}
                  ],
                  "elementsMap": {
                    "root":   {"id": "root",   "type": "PageContainer"},
                    "tabs":   {"id": "tabs",   "type": "Tabs",      "parentId": "root"},
                    "tab1":   {"id": "tab1",   "type": "Tab",       "parentId": "tabs"},
                    "chart1": {"id": "chart1", "type": "ChartPro",  "parentId": "tab1"},
                    "table1": {"id": "table1", "type": "TablePro",  "parentId": "tab1"}
                  }
                }
                """);

        normalizer.normalize(schema, catalog());
        JsonNode tree = root(schema);

        assertEquals(List.of("tabs"), childrenOf(tree, "root"));
        assertEquals(List.of("tab1"), childrenOf(tree, "tabs"));
        assertEquals(List.of("chart1", "table1"), childrenOf(tree, "tab1"),
                "Tabs > Tab > 内容的层级必须保持，Tab 不能被展开删除");
    }

    @Test
    void keepsTabPanelPageInsideTab() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer", "elements": [
                      {"id": "tabs", "type": "Tabs", "elements": [
                        {"id": "tab1", "type": "Tab", "elements": [
                          {"id": "panel1", "type": "TabPanelPage", "elements": [
                            {"id": "chart1", "type": "ChartPro"}
                          ]}
                        ]}
                      ]}
                    ]}
                  ],
                  "elementsMap": {
                    "root":   {"id": "root",   "type": "PageContainer"},
                    "tabs":   {"id": "tabs",   "type": "Tabs",         "parentId": "root"},
                    "tab1":   {"id": "tab1",   "type": "Tab",          "parentId": "tabs"},
                    "panel1": {"id": "panel1", "type": "TabPanelPage", "parentId": "tab1"},
                    "chart1": {"id": "chart1", "type": "ChartPro",     "parentId": "panel1"}
                  }
                }
                """);

        normalizer.normalize(schema, catalog());
        JsonNode tree = root(schema);

        assertEquals(List.of("tab1"), childrenOf(tree, "tabs"));
        assertEquals(List.of("panel1"), childrenOf(tree, "tab1"));
        assertEquals(List.of("chart1"), childrenOf(tree, "panel1"), "内容不能被搬运或丢失");
        assertTrue(schema.path("elementsMap").has("tab1"), "Tab 层必须保留");
    }

    @Test
    void doesNotMoveTypesWithMultipleLegalParents() throws Exception {
        // ChartPro 既能放 TabPanelPage 也能放 Div —— 有多种合法父级，不该被搬走
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer"},
                    {"id": "div1", "type": "Div"},
                    {"id": "chart1", "type": "ChartPro"}
                  ],
                  "elementsMap": {
                    "root":   {"id": "root",   "type": "PageContainer"},
                    "div1":   {"id": "div1",   "type": "Div",      "parentId": "root"},
                    "chart1": {"id": "chart1", "type": "ChartPro", "parentId": "root"}
                  }
                }
                """);

        normalizer.normalize(schema, catalog());
        JsonNode tree = root(schema);

        JsonNode chart = find(tree, "chart1");
        assertFalse(chart.isMissingNode(), "不该把元素弄丢");
        String parent = schema.path("elementsMap").path("chart1").path("parentId").asText();
        assertTrue(parent.isEmpty() || "root".equals(parent) || "div1".equals(parent),
                "有多种合法父级时不要替模型做主：" + parent);
    }
}
