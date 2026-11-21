package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.client.knowledge.ComponentContractProvider;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 组件目录的类型提示注入。
 * <p>
 * 这是压 PROP_TYPE 的直接杠杆：模型看不到类型只能猜，
 * 实测 114 条告警都出在「期望 string 实际 integer」这类猜错上。
 */
class ComponentCatalogEnricherTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private ComponentCatalogEnricher enricher(Map<String, String> contracts) {
        ComponentContractProvider provider = new ComponentContractProvider(null, null, null) {
            @Override
            public ComponentContract get(String type) {
                String json = contracts.get(type);
                if (json == null) {
                    return ComponentContract.missing();
                }
                try {
                    return new ComponentContract(mapper.readTree(json), null, null, "derived", true);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        return new ComponentCatalogEnricher(provider);
    }

    @Test
    void injectsCompactTypesWithEnum() throws Exception {
        Map<String, String> contracts = new HashMap<>();
        contracts.put("Title", """
                {"level":{"type":"integer","enum":[1,2,3,4,5,6]},"text":{"type":"string"}}
                """);
        JsonNode catalog = mapper.readTree("""
                [{"type":"Title","name":"标题"}]
                """);

        enricher(contracts).enrich(catalog);

        JsonNode item = catalog.get(0);
        assertEquals("integer{1|2|3|4|5|6}", item.path("propTypes").path("level").asText());
        assertEquals("string", item.path("propTypes").path("text").asText());
        assertEquals(2, item.path("props").size(), "prop 名仍要保留（改动前行为不能丢）");
    }

    @Test
    void skipsTypesThatAreNotPrimitive() throws Exception {
        Map<String, String> contracts = new HashMap<>();
        contracts.put("Grid", """
                {"gap":{"type":"object"},"unknownProp":{"type":"unknown"},"size":{"type":"string"}}
                """);
        JsonNode catalog = mapper.readTree("""
                [{"type":"Grid","name":"网格"}]
                """);

        enricher(contracts).enrich(catalog);

        JsonNode propTypes = catalog.get(0).path("propTypes");
        assertFalse(propTypes.has("gap"), "object 类型提示了也没用，不注入");
        assertFalse(propTypes.has("unknownProp"), "unknown 不注入");
        assertEquals("string", propTypes.path("size").asText());
    }

    @Test
    void longEnumIsTruncated() throws Exception {
        Map<String, String> contracts = new HashMap<>();
        contracts.put("Select", """
                {"size":{"type":"string","enum":["a","b","c","d","e","f","g","h","i","j","k"]}}
                """);
        JsonNode catalog = mapper.readTree("""
                [{"type":"Select","name":"下拉"}]
                """);

        enricher(contracts).enrich(catalog);

        String hint = catalog.get(0).path("propTypes").path("size").asText();
        assertTrue(hint.contains("…"), "超长枚举要截断，避免吃掉预算：" + hint);
        assertTrue(hint.startsWith("string{" + "a|b|c|d|e|f|g|h"), "前 8 个值保留：" + hint);
    }

    @Test
    void dropsPropTypesWhenContractUnavailable() throws Exception {
        JsonNode catalog = mapper.readTree("""
                [{"type":"NoContract","name":"无契约"}]
                """);

        enricher(Map.of()).enrich(catalog);

        JsonNode item = catalog.get(0);
        assertFalse(item.has("propTypes"), "拿不到契约时不能凭空造字段");
        assertFalse(item.has("props"));
    }

    @Test
    void emptyCatalogIsSafe() {
        enricher(Map.of()).enrich(mapper.createArrayNode());
        enricher(Map.of()).enrich(null);
    }
}
