package com.free.ai.semantic;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReferenceApiNormalizerTest {

    @Test
    void normalizesInlineApiToDataSourceReference() {
        AiJson aiJson = new AiJson();
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("moduleId", "10");
        ObjectNode api = schema.putObject("apis").putObject("api_unit");
        api.put("url", "/api/units?page=1");
        api.put("sourceType", "dataSource");

        ObjectNode refApi = aiJson.mapper().createObjectNode();
        refApi.put("url", "/api/units");
        refApi.put("dataSourceCode", "unit_list");
        ArrayNode references = aiJson.mapper().createArrayNode();
        references.add(aiJson.mapper().createObjectNode().set("apis", aiJson.mapper().createArrayNode().add(refApi)));

        List<String> warnings = new ArrayList<>();
        new ReferenceApiNormalizer().normalize(schema, references, warnings);

        assertThat(api.path("sourceType").asText()).isEqualTo("api");
        assertThat(api.path("dataSourceCode").asText()).isEqualTo("unit_list");
        assertThat(api.path("source").path("mode").asText()).isEqualTo("reference");
        assertThat(api.path("source").path("moduleId").asText()).isEqualTo("10");
        assertThat(warnings).anyMatch(item -> item.contains("归一为平台数据源引用"));
    }
}
