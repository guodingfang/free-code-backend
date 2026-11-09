package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PlanCodeExtractorTest {

    private final AiJson aiJson = new AiJson();

    @Test
    void extractsCodesFromConventionalFields() {
        JsonNode plan = aiJson.read("""
                {
                  "sections": [
                    {"title": "筛选", "dictType": "contract_status", "dataSourceCode": "contract_list"},
                    {"title": "指标", "metricCodes": ["M001", "m002"]}
                  ],
                  "dataSourceCodes": ["contract_list", "counterparty_list"],
                  "dictTypes": ["trade_type"]
                }
                """);

        PlanCodeExtractor.Extracted extracted = PlanCodeExtractor.extract(plan, 20);

        assertThat(extracted.dictTypes()).containsExactly("contract_status", "trade_type");
        assertThat(extracted.dataSourceCodes())
                .containsExactly("contract_list", "counterparty_list");
        assertThat(extracted.metricCodes()).containsExactly("M001", "m002");
    }

    @Test
    void ignoresUnrelatedKeysAndEnforcesLimit() {
        JsonNode plan = aiJson.read("""
                {
                  "title": "页面",
                  "note": {"label": "not_a_dict_field"},
                  "sections": [
                    {"dictType": "a"}, {"dictType": "b"}, {"dictType": "c"}
                  ]
                }
                """);

        PlanCodeExtractor.Extracted extracted = PlanCodeExtractor.extract(plan, 2);

        assertThat(extracted.dictTypes()).containsExactly("a", "b");
    }

    @Test
    void returnsEmptyForNullPlan() {
        PlanCodeExtractor.Extracted extracted = PlanCodeExtractor.extract(null, 10);
        assertThat(extracted.dictTypes()).isEmpty();
        assertThat(extracted.dataSourceCodes()).isEmpty();
        assertThat(extracted.metricCodes()).isEmpty();
    }
}
