package com.free.knowledge.service.support;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PageSchemaExtractorTest {

    private final PageSchemaExtractor extractor = new PageSchemaExtractor();

    @Test
    void extractsElementTypesApisDictsAndVariables() {
        PageSchemaExtractor.Extracted extracted = extractor.extract(sampleSchema());

        assertThat(extracted.pageName()).isEqualTo("中长期贷款分析");
        assertThat(extracted.moduleId()).isEqualTo(12L);
        assertThat(extracted.version()).isEqualTo("1.0.3");
        assertThat(extracted.componentCount()).isEqualTo(3);
        assertThat(extracted.elementTypes()).containsExactly("data-table", "grid", "line-chart");
        assertThat(extracted.apiCodes()).containsExactly("loanTrend");
        assertThat(extracted.dataSourceCodes()).containsExactly("ds_loan_trend");
        assertThat(extracted.dictTypes()).containsExactly("loanType", "region");
        assertThat(extracted.variableCodes()).containsExactly("month");
        assertThat(extracted.summary()).contains("页面「中长期贷款分析」", "共 3 个组件", "line-chart");
        assertThat(extracted.bindings())
                .anySatisfy(binding -> {
                    assertThat(binding.get("elementId")).isEqualTo("el_chart");
                    assertThat(binding.get("api")).isEqualTo("loanTrend");
                });
    }

    @Test
    void hashIsStableAcrossMapOrdering() {
        Map<String, Object> first = sampleSchema();
        Map<String, Object> second = reorderedCopy(first);

        assertThat(extractor.extract(first).schemaHash())
                .isEqualTo(extractor.extract(second).schemaHash());
    }

    @Test
    void walksElementTreeWhenElementsMapMissing() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("pageName", "树结构页面");
        schema.put("apis", Map.of());
        schema.put("elements", List.of(
                Map.of("id", "root", "type", "container", "children", List.of(
                        Map.of("id", "child", "type", "text", "api", "detailApi"),
                        Map.of("id", "table", "type", "data-table")))));

        PageSchemaExtractor.Extracted extracted = extractor.extract(schema);

        assertThat(extracted.componentCount()).isEqualTo(3);
        assertThat(extracted.elementTypes()).containsExactly("container", "data-table", "text");
        assertThat(extracted.bindings()).anySatisfy(binding ->
                assertThat(binding.get("api")).isEqualTo("detailApi"));
    }

    @Test
    void handlesEmptySchemaWithoutThrowing() {
        PageSchemaExtractor.Extracted extracted = extractor.extract(Map.of());

        assertThat(extracted.componentCount()).isZero();
        assertThat(extracted.elementTypes()).isEmpty();
        assertThat(extracted.apiCodes()).isEmpty();
        assertThat(extracted.summary()).contains("未命名");
        assertThat(extracted.schemaHash()).hasSize(64);
    }

    @Test
    void supportsListShapedDictsAndVariables() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("dicts", List.of(Map.of("dictType", "region"), Map.of("code", "tradeType")));
        schema.put("variables", List.of(Map.of("code", "month"), Map.of("name", "region")));

        PageSchemaExtractor.Extracted extracted = extractor.extract(schema);

        assertThat(extracted.dictTypes()).containsExactly("region", "tradeType");
        assertThat(extracted.variableCodes()).containsExactly("month", "region");
    }

    private Map<String, Object> sampleSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("pageId", "1001");
        schema.put("pageName", "中长期贷款分析");
        schema.put("moduleId", "12");
        schema.put("version", "1.0.3");
        schema.put("apis", Map.of(
                "loanTrend", Map.of("dataSourceId", "9001", "dataSourceCode", "ds_loan_trend")));
        schema.put("dicts", Map.of("region", Map.of(), "loanType", Map.of()));
        schema.put("variables", Map.of("month", Map.of("type", "monthRange")));
        schema.put("elements", List.of(
                Map.of("id", "el_root", "type", "grid", "children", List.of("el_chart", "el_table"))));
        schema.put("elementsMap", Map.of(
                "el_root", Map.of("id", "el_root", "type", "grid",
                        "children", List.of("el_chart", "el_table")),
                "el_chart", Map.of("id", "el_chart", "type", "line-chart",
                        "parentId", "el_root", "api", "loanTrend"),
                "el_table", Map.of("id", "el_table", "type", "data-table",
                        "parentId", "el_root", "props", Map.of("columns", List.of(
                                Map.of("field", "region", "dictType", "region"))))));
        return schema;
    }

    private Map<String, Object> reorderedCopy(Map<String, Object> source) {
        List<Map.Entry<String, Object>> entries = new ArrayList<>(source.entrySet());
        java.util.Collections.reverse(entries);
        Map<String, Object> copy = new LinkedHashMap<>();
        entries.forEach(entry -> copy.put(entry.getKey(), entry.getValue()));
        return copy;
    }
}
