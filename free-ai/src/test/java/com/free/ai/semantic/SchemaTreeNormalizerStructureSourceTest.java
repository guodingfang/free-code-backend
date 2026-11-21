package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 树与 map 冲突时该信谁。
 * <p>
 * 背景（实测 G10）：模型经常给出「元素全摊平、parentId 一律指向根」的
 * {@code elementsMap}，但 {@code elements} 树本身是嵌套正确的。
 * <p>
 * 归一化的末尾会**从 elementsMap 重建 elements 树**。如果无条件以 map 为准，
 * 就会把模型辛苦写对的树结构摧毁，把本来能渲染的页面变成一团平铺。
 * <p>
 * 渲染实际用的是 {@code elements} 树，所以「树有嵌套」时必须以树为准，
 * 并把 parentId 反填回 map；只有树本身也是平的时候，map 的 parentId 才有信息量。
 */
class SchemaTreeNormalizerStructureSourceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaTreeNormalizer normalizer = new SchemaTreeNormalizer();

    /** 收集某节点的直接子 id（按树顺序） */
    private List<String> childIds(JsonNode node) {
        List<String> ids = new ArrayList<>();
        for (JsonNode child : node.path("elements")) {
            ids.add(child.path("id").asText());
        }
        return ids;
    }

    private JsonNode findNode(JsonNode node, String id) {
        if (id.equals(node.path("id").asText())) {
            return node;
        }
        for (JsonNode child : node.path("elements")) {
            JsonNode found = findNode(child, id);
            if (!found.isMissingNode()) {
                return found;
            }
        }
        return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
    }

    @Test
    void keepsTreeNestingWhenMapParentIdIsFlat() throws Exception {
        // 树：PageContainer > SearchForm > Select（嵌套正确）
        // map：Select 的 parentId 谎报为根（模型常见错误）
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "el_root", "type": "PageContainer", "elements": [
                      {"id": "el_sf", "type": "SearchForm", "elements": [
                        {"id": "el_sel", "type": "Select"}
                      ]}
                    ]}
                  ],
                  "elementsMap": {
                    "el_root": {"id": "el_root", "type": "PageContainer"},
                    "el_sf":   {"id": "el_sf", "type": "SearchForm", "parentId": "el_root"},
                    "el_sel":  {"id": "el_sel", "type": "Select", "parentId": "el_root"}
                  }
                }
                """);

        normalizer.normalize(schema, null);

        JsonNode elements = schema.get("elements");
        assertEquals(1, elements.size(), "顶层仍应只有一个 PageContainer 根");
        JsonNode root = elements.get(0);
        assertEquals("el_root", root.path("id").asText());
        assertEquals(List.of("el_sf"), childIds(root), "SearchForm 必须仍挂在根下");

        JsonNode searchForm = findNode(root, "el_sf");
        assertEquals(List.of("el_sel"), childIds(searchForm),
                "Select 必须仍在 SearchForm 下，不能被摊平到根");

        // parentId 要被反填成树的真实关系，否则校验器的「父子一致性」检查会报错
        assertEquals("el_sf", schema.path("elementsMap").path("el_sel").path("parentId").asText(),
                "map 里的 parentId 应被树的真实层级纠正");
    }

    @Test
    void usesMapOrderWhenTreeIsFlat() throws Exception {
        // 树也是平的：全部同级，此时只能靠 map 的 parentId
        JsonNode schema = mapper.readTree("""
                {
                  "elements": [
                    {"id": "el_root", "type": "PageContainer"},
                    {"id": "el_sf", "type": "SearchForm"},
                    {"id": "el_sel", "type": "Select"}
                  ],
                  "elementsMap": {
                    "el_root": {"id": "el_root", "type": "PageContainer"},
                    "el_sf":   {"id": "el_sf", "type": "SearchForm", "parentId": "el_root"},
                    "el_sel":  {"id": "el_sel", "type": "Select", "parentId": "el_sf"}
                  }
                }
                """);

        normalizer.normalize(schema, null);

        JsonNode elements = schema.get("elements");
        assertEquals(1, elements.size(), "顶层应只剩根");
        JsonNode root = elements.get(0);
        assertEquals("el_root", root.path("id").asText());
        JsonNode searchForm = findNode(root, "el_sf");
        assertTrue(!searchForm.isMissingNode(), "SearchForm 应在根下");
        assertEquals(List.of("el_sel"), childIds(searchForm),
                "树是平的时候要用 map 的 parentId 恢复层级");
    }
}
