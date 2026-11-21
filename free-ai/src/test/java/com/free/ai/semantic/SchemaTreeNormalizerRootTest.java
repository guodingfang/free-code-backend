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
}
