package com.free.ai.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.client.knowledge.ComponentContractProvider;
import com.free.ai.client.page.PageResourceClient;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PageSchemaValidatorTest {

    private final AiJson aiJson = new AiJson();
    private final ComponentContractProvider contractProvider = mock(ComponentContractProvider.class);
    private final PageResourceClient resourceClient = mock(PageResourceClient.class);
    private PageSchemaValidator validator;

    @BeforeEach
    void setUp() {
        // 目录可用，类型齐全
        ComponentCatalogProvider catalogProvider = () -> {
            ArrayNode catalog = aiJson.mapper().createArrayNode();
            catalog.addObject().put("type", "container").set("childTypes",
                    aiJson.mapper().createArrayNode().add("line-chart"));
            catalog.addObject().put("type", "line-chart");
            // 在目录中，但不允许作为 container 的子元素
            catalog.addObject().put("type", "metric-card");
            return catalog;
        };
        validator = new PageSchemaValidator(catalogProvider, contractProvider, resourceClient,
                new ComponentPropsChecker(contractProvider));
        when(resourceClient.snapshot()).thenReturn(snapshot(
                Set.of("ds_contract"), Set.of("tradeType"), Set.of("month"), Set.of("101")));
    }

    @Test
    void validatesConsistentSchema() {
        when(contractProvider.get("container")).thenReturn(contract(
                "{\"padding\":{\"type\":\"number\"}}"));
        when(contractProvider.get("line-chart")).thenReturn(contract(
                "{\"title\":{\"type\":\"string\"}}"));

        ValidationResult result = validator.validate(validSchema());

        assertThat(result.isValidated()).isTrue();
        assertThat(result.getErrors()).isEmpty();
        assertThat(result.getCatalogCoverage()).isEqualTo("high");
    }

    @Test
    void reportsDuplicateIdsAndMapMismatch() {
        ObjectNode schema = validSchema();
        ObjectNode root = (ObjectNode) schema.get("elements").get(0);
        ObjectNode duplicate = root.get("children").get(0).deepCopy();
        duplicate.put("id", "root");
        ((ArrayNode) root.get("children")).add(duplicate);
        ((ObjectNode) schema.get("elementsMap")).remove("chart");

        ValidationResult result = validator.validate(schema);

        assertThat(result.isValidated()).isFalse();
        assertThat(codes(result.getErrors())).contains("ELEMENT_ID");
    }

    @Test
    void reportsUnknownComponent() {
        ObjectNode schema = validSchema();
        ObjectNode root = (ObjectNode) schema.get("elements").get(0);
        ((ObjectNode) root.get("children").get(0)).put("type", "ghost");

        ValidationResult result = validator.validate(schema);

        assertThat(result.isValidated()).isFalse();
        assertThat(result.getErrors())
                .anyMatch(issue -> "UNKNOWN_COMPONENT".equals(issue.getCode())
                        && issue.getMessage().contains("ghost"));
    }

    @Test
    void errorsOnChildTypeViolation() {
        ObjectNode schema = validSchema();
        // container 只允许 line-chart；metric-card 在目录中但不是合法子类型
        ObjectNode root = (ObjectNode) schema.get("elements").get(0);
        ((ObjectNode) root.get("children").get(0)).put("type", "metric-card");

        ValidationResult result = validator.validate(schema);

        assertThat(result.isValidated()).isFalse();
        assertThat(codes(result.getErrors())).contains("CHILD_TYPE");
    }

    @Test
    void reportsMissingResources() {
        when(resourceClient.snapshot()).thenReturn(snapshot(
                Set.of(), Set.of(), Set.of(), Set.of()));

        ValidationResult result = validator.validate(validSchema());

        assertThat(result.isValidated()).isFalse();
        assertThat(codes(result.getErrors())).contains("MISSING_RESOURCE");
        assertThat(result.getErrors()).anyMatch(issue -> issue.getMessage().contains("ds_contract"));
    }

    @Test
    void degradesToWarningWhenPageUnreachable() {
        when(resourceClient.snapshot()).thenReturn(
                PageResourceClient.ResourceSnapshot.unavailable("free-page 不可达"));

        ValidationResult result = validator.validate(validSchema());

        assertThat(result.isValidated()).isTrue();
        assertThat(codes(result.getWarnings())).contains("RESOURCE_UNREACHABLE");
    }

    @Test
    void reportsUnknownPropAndTypeMismatch() {
        when(contractProvider.get("line-chart")).thenReturn(contract(
                "{\"title\":{\"type\":\"number\"}}"));

        ValidationResult result = validator.validate(validSchema());

        assertThat(result.isValidated()).isTrue();
        assertThat(codes(result.getWarnings())).contains("PROP_TYPE", "UNKNOWN_PROP");
    }

    @Test
    void shapeErrorStopsFurtherChecks() {
        ValidationResult result = validator.validate(aiJson.mapper().createObjectNode());

        assertThat(result.isValidated()).isFalse();
        assertThat(codes(result.getErrors())).contains("SCHEMA_SHAPE");
        assertThat(result.getCatalogCoverage()).isEqualTo("low");
    }

    private ObjectNode validSchema() {
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageName", "交易分析");
        schema.put("moduleId", "101");
        schema.putObject("apis").putObject("contract").put("dataSourceCode", "ds_contract");
        schema.putObject("dicts").putObject("tradeType");
        schema.putObject("variables").putObject("month");

        ObjectNode root = aiJson.mapper().createObjectNode();
        root.put("id", "root");
        root.put("type", "container");
        root.putObject("props").put("padding", 8);
        ObjectNode chart = aiJson.mapper().createObjectNode();
        chart.put("id", "chart");
        chart.put("type", "line-chart");
        chart.put("parentId", "root");
        ObjectNode chartProps = chart.putObject("props");
        chartProps.put("title", "电量");
        chartProps.put("unknown", 1);
        root.putArray("children").add(chart);

        schema.putArray("elements").add(root);
        ObjectNode map = schema.putObject("elementsMap");
        map.set("root", root.deepCopy());
        map.set("chart", chart.deepCopy());
        return schema;
    }

    private ComponentContractProvider.ComponentContract contract(String propsJson) {
        JsonNode props = aiJson.tryRead(propsJson);
        return new ComponentContractProvider.ComponentContract(props, null, null, "derived", true);
    }

    private PageResourceClient.ResourceSnapshot snapshot(Set<String> dataSources, Set<String> dicts,
                                                         Set<String> variables, Set<String> modules) {
        return new PageResourceClient.ResourceSnapshot(true, dataSources,
                true, dicts, true, variables, true, modules);
    }

    private java.util.List<String> codes(java.util.List<ValidationIssue> issues) {
        return issues.stream().map(ValidationIssue::getCode).toList();
    }
}
