package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 页面根归一：`elements` 只能是「一个 PageContainer」。
 * <p>
 * 背景：模型在空模板下会自己造一个 {@code Div} 当根（Div 是布局容器，不是页面容器），
 * 而 Agent 路径稳定输出 PageContainer —— 两条路径因此分叉。
 * 这里做确定性修正，零模型成本、100% 生效，而不是指望模型遵守 prompt。
 */
class SchemaTreeNormalizerRootTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaTreeNormalizer normalizer = new SchemaTreeNormalizer();

    @Test
    void wrapsDivRootIntoPageContainer() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "el_page", "type": "Div",
                     "elements": [{"id": "el_t", "type": "Title"}]}
                  ],
                  "elementsMap": {
                    "el_page": {"id": "el_page", "type": "Div",
                                "elements": [{"id": "el_t", "type": "Title"}]},
                    "el_t": {"id": "el_t", "type": "Title", "parentId": "el_page"}
                  }
                }
                """);

        List<String> warnings = normalizer.normalize(schema, null);

        JsonNode elements = schema.get("elements");
        assertEquals(1, elements.size(), "顶层必须只剩一个根");
        assertEquals("PageContainer", elements.get(0).path("type").asText());

        String rootId = elements.get(0).path("id").asText();
        JsonNode rootChildren = elements.get(0).path("elements");
        assertEquals(1, rootChildren.size(), "原 Div 应成为子节点");
        assertEquals("el_page", rootChildren.get(0).path("id").asText());
        assertEquals(rootId, rootChildren.get(0).path("parentId").asText(),
                "子节点要指回新根，否则树重建时又会散开");

        JsonNode mapped = schema.path("elementsMap").path(rootId);
        assertFalse(mapped.isMissingNode(), "新根必须进 elementsMap");
        assertEquals("PageContainer", mapped.path("type").asText());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("PageContainer")),
                "要留一条 warning 说明做过补齐：" + warnings);
    }

    @Test
    void keepsExistingPageContainerUntouched() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "el_page", "type": "PageContainer",
                     "elements": [{"id": "el_t", "type": "Title"}]}
                  ],
                  "elementsMap": {
                    "el_page": {"id": "el_page", "type": "PageContainer"},
                    "el_t": {"id": "el_t", "type": "Title", "parentId": "el_page"}
                  }
                }
                """);

        List<String> warnings = normalizer.normalize(schema, null);

        assertEquals("PageContainer", schema.path("elements").get(0).path("type").asText());
        assertEquals("el_page", schema.path("elements").get(0).path("id").asText(),
                "已是合契约的根就不该换 id");
        assertTrue(warnings.stream().noneMatch(w -> w.contains("PageContainer")),
                "没改动就不该报补齐：" + warnings);
    }

    @Test
    void wrapsMultipleTopLevelElements() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "a", "type": "Title"},
                    {"id": "b", "type": "TablePro"}
                  ],
                  "elementsMap": {
                    "a": {"id": "a", "type": "Title"},
                    "b": {"id": "b", "type": "TablePro"}
                  }
                }
                """);

        normalizer.normalize(schema, null);

        JsonNode elements = schema.get("elements");
        assertEquals(1, elements.size(), "多个顶层元素要收进同一个根");
        assertEquals("PageContainer", elements.get(0).path("type").asText());
        assertEquals(2, elements.get(0).path("elements").size());
    }

    @Test
    void rootIdDoesNotCollideWithExisting() throws Exception {
        // 冲突 id 必须留在树里，否则会被 pruneElementsMap 当孤儿剔除、根本不构成冲突
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "x", "type": "Div",
                     "elements": [{"id": "el_page_root", "type": "Title"}]}
                  ],
                  "elementsMap": {
                    "x": {"id": "x", "type": "Div",
                          "elements": [{"id": "el_page_root", "type": "Title"}]},
                    "el_page_root": {"id": "el_page_root", "type": "Title", "parentId": "x"}
                  }
                }
                """);

        normalizer.normalize(schema, null);

        String rootId = schema.path("elements").get(0).path("id").asText();
        assertTrue(!"el_page_root".equals(rootId), "不能复用已占用的 id：" + rootId);
        assertEquals("Title", schema.path("elementsMap").path("el_page_root").path("type").asText(),
                "被占用的旧元素不能被覆盖成 PageContainer");
    }

    @Test
    void nestsSiblingsIntoExistingPageContainer() throws Exception {
        // 模型偶发的扁平输出：PageContainer 在顶层，但和别的元素并排。
        // 正确做法是把它们收进 PageContainer，而不是再套一层（少一层嵌套、免一次 repair）
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "el_page", "type": "PageContainer", "elements": []},
                    {"id": "el_t", "type": "Title"},
                    {"id": "el_tb", "type": "TablePro"}
                  ],
                  "elementsMap": {
                    "el_page": {"id": "el_page", "type": "PageContainer", "elements": []},
                    "el_t": {"id": "el_t", "type": "Title"},
                    "el_tb": {"id": "el_tb", "type": "TablePro"}
                  }
                }
                """);

        List<String> warnings = normalizer.normalize(schema, null);

        JsonNode elements = schema.get("elements");
        assertEquals(1, elements.size(), "顶层必须只剩 PageContainer");
        assertEquals("el_page", elements.get(0).path("id").asText(), "应复用已有容器而不是新建");

        JsonNode children = elements.get(0).path("elements");
        assertEquals(2, children.size(), "同级元素要被收进容器：" + children);
        for (JsonNode child : children) {
            assertEquals("el_page", child.path("parentId").asText(), "收进去的节点要指回容器");
        }
        assertEquals("el_page", schema.path("elementsMap").path("el_t").path("parentId").asText(),
                "elementsMap 里的 parentId 也要同步");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("收进根容器")), "要留 warning：" + warnings);
    }

    @Test
    void emptyElementsIsLeftAlone() throws Exception {
        JsonNode schema = mapper.readTree("""
                {"elements": [], "elementsMap": {}}
                """);

        normalizer.normalize(schema, null);

        assertTrue(schema.path("elements").isEmpty(), "空页面不该凭空造根");
    }

    /**
     * 模型只给了完整的 elements 树、没有 elementsMap：从树重建，而不是让整页作废。
     * 实测（2026-12-24 晋E8 现货交易决策）模型输出 elements 树 22 个元素，elementsMap 整个缺失。
     */
    @Test
    void rebuildsElementsMapFromTreeWhenMissing() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer",
                     "elements": [
                       {"id": "sf", "type": "SearchForm"},
                       {"id": "card", "type": "CardPro",
                        "elements": [{"id": "tbl", "type": "TablePro"}]}
                     ]}
                  ]
                }
                """);

        List<String> warnings = normalizer.normalize(schema, null);

        JsonNode map = schema.path("elementsMap");
        assertEquals(4, map.size(), "树里每个节点都要进 elementsMap: " + map);
        assertEquals("root", map.path("sf").path("parentId").asText());
        assertEquals("root", map.path("card").path("parentId").asText());
        assertEquals("card", map.path("tbl").path("parentId").asText());
        assertEquals(1, schema.path("elements").size());
        assertEquals("root", schema.path("elements").get(0).path("id").asText());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("重建 elementsMap")), "要留 warning：" + warnings);
    }

    /**
     * elementsMap 里有、elements 树里没挂上、也没有 parentId 的「孤儿」节点：
     * 已有 PageContainer 根时把它们收进根，而不是变成第二个顶层节点触发「页面结构扁平」。
     * 实测（2026-12-24 晋E6 电价分析）2 个「上月/当月」按钮只在 elementsMap 里。
     */
    @Test
    void adoptsOrphanMapEntriesIntoExistingPageContainer() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer",
                     "elements": [{"id": "tbl", "type": "TablePro"}]}
                  ],
                  "elementsMap": {
                    "root": {"id": "root", "type": "PageContainer"},
                    "tbl": {"id": "tbl", "type": "TablePro", "parentId": "root"},
                    "orphan": {"id": "orphan", "type": "Button"}
                  }
                }
                """);

        List<String> warnings = normalizer.normalize(schema, null);

        JsonNode elements = schema.path("elements");
        assertEquals(1, elements.size(), "顶层必须只剩 PageContainer: " + elements);
        assertEquals("root", elements.get(0).path("id").asText());
        boolean orphanUnderRoot = false;
        for (JsonNode child : elements.get(0).path("elements")) {
            if ("orphan".equals(child.path("id").asText())) {
                orphanUnderRoot = true;
                assertEquals("root", child.path("parentId").asText());
            }
        }
        assertTrue(orphanUnderRoot, "孤儿节点应被收进 PageContainer: " + elements);
        assertEquals("root", schema.path("elementsMap").path("orphan").path("parentId").asText());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("收进 PageContainer")), "要留 warning：" + warnings);
    }

    /**
     * 模型造出没有 name 的插槽时把它丢掉（元素仍按 parentId 留在树里）。
     * 否则同一元素既在树里又在槽里，校验会报「元素 id 重复」。
     * 实测（2026-12-24 晋E8）parse-repair 的输出把 SideList 与右侧 Div 放进 name=null 的槽。
     */
    @Test
    void dropsNamelessSlotAndKeepsItsElementsOnceInTree() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "root", "type": "PageContainer",
                     "elements": [
                       {"id": "sf", "type": "SearchForm", "elements": [],
                        "slots": [
                          {"elements": [{"id": "btn", "type": "Button"}]},
                          {"name": "extra", "elements": [{"id": "btn2", "type": "Button"}]}
                        ]}
                     ]}
                  ],
                  "elementsMap": {
                    "root": {"id": "root", "type": "PageContainer"},
                    "sf": {"id": "sf", "type": "SearchForm", "parentId": "root"},
                    "btn": {"id": "btn", "type": "Button", "parentId": "sf"},
                    "btn2": {"id": "btn2", "type": "Button", "parentId": "sf"}
                  }
                }
                """);

        normalizer.normalize(schema, null);

        JsonNode searchForm = schema.path("elementsMap").path("sf");
        JsonNode slots = searchForm.path("slots");
        assertEquals(1, slots.size(), "无名插槽应被丢弃，只留 extra: " + slots);
        assertEquals("extra", slots.get(0).path("name").asText());
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (JsonNode slotElement : slots.get(0).path("elements")) {
            ids.add(slotElement.path("id").asText());
        }
        assertTrue(ids.contains("btn") && ids.contains("btn2"),
                "原无名插槽里的按钮应归入 extra 插槽，而不是丢失：" + ids);
    }
}
