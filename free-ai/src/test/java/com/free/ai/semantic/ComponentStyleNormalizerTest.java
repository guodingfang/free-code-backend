package com.free.ai.semantic;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.knowledge.ComponentContractProvider;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ComponentStyleNormalizerTest {

    @Test
    void fillsOnlyMissingStyleDefaults() {
        AiJson aiJson = new AiJson();
        ObjectNode schema = aiJson.mapper().createObjectNode();
        ObjectNode map = schema.putObject("elementsMap");
        ObjectNode element = map.putObject("ChartPro_1");
        element.put("id", "ChartPro_1");
        element.put("type", "ChartPro");
        ObjectNode config = element.putObject("config");
        config.putObject("props");
        config.putObject("style").put("height", "100px");

        ComponentContractProvider contracts = mock(ComponentContractProvider.class);
        ObjectNode defaults = JsonNodeFactory.instance.objectNode();
        defaults.put("height", "400px");
        defaults.put("backgroundColor", "var(--background-color)");
        when(contracts.get("ChartPro")).thenReturn(
                new ComponentContractProvider.ComponentContract(null, null, defaults, "derived", true));

        var warnings = new ComponentStyleNormalizer(contracts).apply(schema);

        assertThat(config.path("style").path("height").asText()).isEqualTo("100px");
        assertThat(config.path("style").path("backgroundColor").asText())
                .isEqualTo("var(--background-color)");
        assertThat(warnings).anyMatch(item -> item.contains("样式默认值"));
    }
}
