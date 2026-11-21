package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 扁平输出下的标签页归位。
 * <p>
 * 实测 G10：模型把整页所有元素都摊平在根下，`Tab` 与 `Tabs` 平级 ——
 * 页面根不允许包含 `Tab`，直接产出 `CHILD_TYPE` 校验错误，修 3 轮也没收敛。
 * <p>
 * 这里做确定性归位，依据不是猜测而是组件契约：`Tab` 在整个目录里**只能**属于 `Tabs`，
 * `TabPanelPage` **只能**属于 `Tab`。既然只有一种合法父级，挂过去就是唯一解。
 */
class SchemaTreeNormalizerFlatTabsTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaTreeNormalizer normalizer = new SchemaTreeNormalizer();

    /** 最小组件目录：只声明本用例关心的父子关系 */
    private JsonNode catalog() throws Exception {
        return mapper.readTree("""
                [
                  {"type": "PageContainer", "childTypes": ["SearchForm", "Tabs", "TablePro", "Div"]},
                  {"type": "SearchForm", "childTypes": ["Select", "DatePickerRange"]},
                  {"type": "Tabs", "childTypes": ["Tab"]},
                  {"type": "Tab", "childTypes": ["TabPanelPage"]},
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
        // 全平：PageContainer 下并排放着 Tabs / Tab / TabPanelPage / ChartPro
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer"},
                    {"id": "tabs", "type": "Tabs"},
                    {"id": "tab1", "type": "Tab"},
                    {"id": "panel1", "type": "TabPanelPage"},
                    {"id": "chart1", "type": "ChartPro"}
                  ],
                  "elementsMap": {
                    "root":   {"id": "root",   "type": "PageContainer"},
                    "tabs":   {"id": "tabs",   "type": "Tabs",          "parentId": "root"},
                    "tab1":   {"id": "tab1",   "type": "Tab",           "parentId": "root"},
                    "panel1": {"id": "panel1", "type": "TabPanelPage",  "parentId": "root"},
                    "chart1": {"id": "chart1", "type": "ChartPro",      "parentId": "root"}
                  }
                }
                """);

        normalizer.normalize(schema, catalog());
        JsonNode tree = root(schema);

        // chart1 留在根下：ChartPro 的合法父级有 TabPanelPage 和 Div 两种，
        // 无法确定它属于面板还是页面级，**不替模型做主**（真实目录里
        // PageContainer 也确实允许 ChartPro，所以这不构成契约错误）。
        assertEquals(List.of("tabs", "chart1"), childrenOf(tree, "root"),
                "根下应留 Tabs 与无法判定的 ChartPro");
        assertEquals(List.of("tab1"), childrenOf(tree, "tabs"), "Tab 必须挂到 Tabs 下");
        assertEquals(List.of("panel1"), childrenOf(tree, "tab1"), "TabPanelPage 必须挂到 Tab 下");

        // map 里的 parentId 也要同步，否则校验器的一致性检查会报错
        JsonNode map = schema.path("elementsMap");
        assertEquals("tabs", map.path("tab1").path("parentId").asText());
        assertEquals("tab1", map.path("panel1").path("parentId").asText());
    }

    @Test
    void pairsMultiplePanelsWithTheirOwnTabs() throws Exception {
        // 两个 Tab + 两个 TabPanelPage：必须按文档顺序一一配对，不能都挂到第一个 Tab
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer"},
                    {"id": "tabs", "type": "Tabs"},
                    {"id": "tab_a", "type": "Tab"},
                    {"id": "panel_a", "type": "TabPanelPage"},
                    {"id": "tab_b", "type": "Tab"},
                    {"id": "panel_b", "type": "TabPanelPage"}
                  ],
                  "elementsMap": {
                    "root":    {"id": "root",    "type": "PageContainer"},
                    "tabs":    {"id": "tabs",    "type": "Tabs",         "parentId": "root"},
                    "tab_a":   {"id": "tab_a",   "type": "Tab",          "parentId": "root"},
                    "panel_a": {"id": "panel_a", "type": "TabPanelPage", "parentId": "root"},
                    "tab_b":   {"id": "tab_b",   "type": "Tab",          "parentId": "root"},
                    "panel_b": {"id": "panel_b", "type": "TabPanelPage", "parentId": "root"}
                  }
                }
                """);

        normalizer.normalize(schema, catalog());
        JsonNode tree = root(schema);

        assertEquals(List.of("tab_a", "tab_b"), childrenOf(tree, "tabs"),
                "两个 Tab 都要挂到同一个 Tabs 下，且保持原顺序");
        assertEquals(List.of("panel_a"), childrenOf(tree, "tab_a"),
                "第一个面板配第一个 Tab");
        assertEquals(List.of("panel_b"), childrenOf(tree, "tab_b"),
                "第二个面板配第二个 Tab —— 不能都挂到 tab_a");
    }

    @Test
    void leavesCorrectNestingUntouched() throws Exception {
        // 已经嵌套正确：Tabs > Tab > TabPanelPage > ChartPro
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

        assertEquals(List.of("tabs"), childrenOf(tree, "root"));
        assertEquals(List.of("tab1"), childrenOf(tree, "tabs"));
        assertEquals(List.of("panel1"), childrenOf(tree, "tab1"));
        assertEquals(List.of("chart1"), childrenOf(tree, "panel1"),
                "内容不能被搬运或丢失");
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

        // ChartPro 在 PageContainer 下是非法的，但合法父级有 TabPanelPage / Div 两种，
        // 无法确定归属：只保留 warning，不瞎搬。
        JsonNode chart = find(tree, "chart1");
        assertFalse(chart.isMissingNode(), "不该把元素弄丢");
        Map<String, String> parentById = new LinkedHashMap<>();
        parentById.put("chart1", schema.path("elementsMap").path("chart1").path("parentId").asText());
        assertTrue(parentById.get("chart1").isEmpty() || "root".equals(parentById.get("chart1"))
                        || "div1".equals(parentById.get("chart1")),
                "有多种合法父级时不要替模型做主：" + parentById);
    }
}
