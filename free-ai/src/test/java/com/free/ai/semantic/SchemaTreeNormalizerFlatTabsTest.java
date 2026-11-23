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
 * 平台**没有 `Tab` 组件** —— 注册表里只有 `Tabs` 和 `TabPanelPage`。
 * 正确结构是两层：{@code Tabs > TabPanelPage > 内容}，页签标题取面板的
 * {@code config.props.title}。
 * <p>
 * 历史教训：曾经为了让校验器不报 {@code CHILD_TYPE}，约定成
 * 「{@code Tabs > Tab > TabPanelPage}」三层并自动补 `Tab` 节点，
 * 结果模型照做、校验全绿，但**编辑器渲染不出标签页内容**。
 * 实测同一份 schema 只删掉 `Tab` 层（或把图表提到 `PageContainer` 下），
 * canvas 就从 0 变成 2/1，三次复现。所以这里既要求「扁平输出能归位」，
 * 也要求「旧的 Tab 层会被主动展开」。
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
                  {"type": "Tabs", "childTypes": ["TabPanelPage"]},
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
    void movesFlatPanelUnderSiblingTabs() throws Exception {
        // 扁平：Tabs 与 TabPanelPage 都挂在根下
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer"},
                    {"id": "tabs", "type": "Tabs"},
                    {"id": "panel1", "type": "TabPanelPage"},
                    {"id": "chart1", "type": "ChartPro"}
                  ],
                  "elementsMap": {
                    "root":   {"id": "root",   "type": "PageContainer"},
                    "tabs":   {"id": "tabs",   "type": "Tabs",          "parentId": "root"},
                    "panel1": {"id": "panel1", "type": "TabPanelPage",  "parentId": "root"},
                    "chart1": {"id": "chart1", "type": "ChartPro",      "parentId": "root"}
                  }
                }
                """);

        normalizer.normalize(schema, catalog());
        JsonNode tree = root(schema);

        // chart1 留在根下：ChartPro 的合法父级有 TabPanelPage 和 Div 两种，无法判定归属，
        // 不替模型做主（真实目录里 PageContainer 也确实允许 ChartPro）。
        assertEquals(List.of("tabs", "chart1"), childrenOf(tree, "root"),
                "根下应留 Tabs 与无法判定的 ChartPro");
        assertEquals(List.of("panel1"), childrenOf(tree, "tabs"),
                "TabPanelPage 必须挂到 Tabs 下（两层，不要再插 Tab）");

        assertEquals("tabs", schema.path("elementsMap").path("panel1").path("parentId").asText(),
                "map 里的 parentId 也要同步");
    }

    @Test
    void keepsMultiplePanelsInOrder() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer"},
                    {"id": "tabs", "type": "Tabs"},
                    {"id": "panel_a", "type": "TabPanelPage"},
                    {"id": "panel_b", "type": "TabPanelPage"}
                  ],
                  "elementsMap": {
                    "root":    {"id": "root",    "type": "PageContainer"},
                    "tabs":    {"id": "tabs",    "type": "Tabs",         "parentId": "root"},
                    "panel_a": {"id": "panel_a", "type": "TabPanelPage", "parentId": "root"},
                    "panel_b": {"id": "panel_b", "type": "TabPanelPage", "parentId": "root"}
                  }
                }
                """);

        normalizer.normalize(schema, catalog());
        JsonNode tree = root(schema);

        assertEquals(List.of("panel_a", "panel_b"), childrenOf(tree, "tabs"),
                "两个面板都挂到同一个 Tabs 下，且保持文档顺序（顺序就是页签顺序）");
    }

    @Test
    void leavesCorrectTwoLayerNestingUntouched() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer", "elements": [
                      {"id": "tabs", "type": "Tabs", "elements": [
                        {"id": "panel1", "type": "TabPanelPage", "elements": [
                          {"id": "chart1", "type": "ChartPro"},
                          {"id": "table1", "type": "TablePro"}
                        ]}
                      ]}
                    ]}
                  ],
                  "elementsMap": {
                    "root":   {"id": "root",   "type": "PageContainer"},
                    "tabs":   {"id": "tabs",   "type": "Tabs",         "parentId": "root"},
                    "panel1": {"id": "panel1", "type": "TabPanelPage", "parentId": "tabs"},
                    "chart1": {"id": "chart1", "type": "ChartPro",     "parentId": "panel1"},
                    "table1": {"id": "table1", "type": "TablePro",     "parentId": "panel1"}
                  }
                }
                """);

        normalizer.normalize(schema, catalog());
        JsonNode tree = root(schema);

        assertEquals(List.of("tabs"), childrenOf(tree, "root"));
        assertEquals(List.of("panel1"), childrenOf(tree, "tabs"));
        assertEquals(List.of("chart1", "table1"), childrenOf(tree, "panel1"),
                "内容不能被搬运或丢失");
    }

    /**
     * 旧的「三层」结构会被展开：{@code Tab} 不是注册组件，留着它编辑器不渲染页签内容。
     */
    @Test
    void unwrapsLegacyTabLayer() throws Exception {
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

        assertTrue(find(tree, "tab1").isMissingNode(), "Tab 层必须被删掉");
        assertTrue(schema.path("elementsMap").path("tab1").isMissingNode(),
                "elementsMap 里的 Tab 也要清掉，否则一致性检查会报错");
        assertEquals(List.of("panel1"), childrenOf(tree, "tabs"), "面板直接挂到 Tabs 下");
        assertEquals(List.of("chart1"), childrenOf(tree, "panel1"), "图表不能丢");
        assertEquals("tabs", schema.path("elementsMap").path("panel1").path("parentId").asText());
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
