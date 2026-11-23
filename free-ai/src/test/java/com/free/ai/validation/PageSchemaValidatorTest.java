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

    /**
     * 业务图表/表格组件未绑数据源必须告警。
     * <p>
     * 为什么专门锁这条：{@code ChartPro} / {@code TablePro} 是本平台实际在用的组件名，
     * 早期「需要数据来源的组件」集合里只有 {@code LineChart} / {@code Table} 这类原始名，
     * 于是「图表一条数据都没有」的页面完全不告警 —— 实测三条用例生成出 0 接口的空白页面却判 PASS。
     * 这类页面在编辑器里是全空的，属于最严重的质量事故。
     */
    @Test
    void warnsWhenBusinessChartHasNoDataSource() {
        PageSchemaValidator local = validatorWithBusinessComponents();

        ValidationResult unbound = local.validate(businessSchema(null));
        assertThat(codes(unbound.getWarnings())).contains("NO_DATA_BINDING");

        // 绑了 apiId 就不该再报
        ValidationResult bound = local.validate(businessSchema("api_sum"));
        assertThat(codes(bound.getWarnings())).doesNotContain("NO_DATA_BINDING");
    }

    private PageSchemaValidator validatorWithBusinessComponents() {
        ComponentCatalogProvider catalogProvider = () -> {
            ArrayNode catalog = aiJson.mapper().createArrayNode();
            catalog.addObject().put("type", "PageContainer").set("childTypes",
                    aiJson.mapper().createArrayNode().add("ChartPro").add("TablePro"));
            catalog.addObject().put("type", "ChartPro");
            catalog.addObject().put("type", "TablePro");
            return catalog;
        };
        return new PageSchemaValidator(catalogProvider, contractProvider, resourceClient,
                new ComponentPropsChecker(contractProvider));
    }

    /** 一个只含图表与表格的页面；apiId 为 null 时两个组件都没有数据来源 */
    private ObjectNode businessSchema(String apiId) {
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageName", "营收看板");
        schema.put("moduleId", "101");
        schema.putObject("apis");
        schema.putObject("dicts");
        schema.putObject("variables");

        ObjectNode root = aiJson.mapper().createObjectNode();
        root.put("id", "root");
        root.put("type", "PageContainer");
        ObjectNode chart = aiJson.mapper().createObjectNode();
        chart.put("id", "chart");
        chart.put("type", "ChartPro");
        chart.put("parentId", "root");
        ObjectNode chartApi = chart.putObject("config").putObject("api");
        if (apiId == null) {
            chartApi.putNull("apiId");
        } else {
            chartApi.put("apiId", apiId);
        }
        root.putArray("children").add(chart);

        schema.putArray("elements").add(root);
        ObjectNode map = schema.putObject("elementsMap");
        map.set("root", root.deepCopy());
        map.set("chart", chart.deepCopy());
        return schema;
    }

    private ObjectNode validSchema() {        ObjectNode schema = aiJson.mapper().createObjectNode();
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

    @Test
    void reportsFlatStructureWhenPageContainerHasSiblings() {
        // 实测缺陷：模型整体输出扁平结构（22 个元素全在同一层、没有任何 parentId），
        // 树重建器拿不到父子线索，前端会渲染成一整列同级元素。
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageName", "营收总览");
        ArrayNode elements = schema.putArray("elements");
        ObjectNode root = aiJson.mapper().createObjectNode();
        root.put("id", "el_page");
        root.put("type", "PageContainer");
        elements.add(root);
        for (int i = 1; i <= 3; i++) {
            ObjectNode block = aiJson.mapper().createObjectNode();
            block.put("id", "el_block_" + i);
            block.put("type", "line-chart");
            elements.add(block);
        }
        ObjectNode map = schema.putObject("elementsMap");
        map.set("el_page", root.deepCopy());

        ValidationResult result = validator.validate(schema);

        assertThat(result.isValidated()).isFalse();
        assertThat(result.getErrors())
                .anyMatch(issue -> "SCHEMA_SHAPE".equals(issue.getCode())
                        && issue.getMessage().contains("页面结构扁平"));
    }

    @Test
    void acceptsSinglePageContainerRoot() {
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageName", "营收总览");
        ObjectNode root = aiJson.mapper().createObjectNode();
        root.put("id", "el_page");
        root.put("type", "PageContainer");
        ObjectNode child = aiJson.mapper().createObjectNode();
        child.put("id", "el_chart");
        child.put("type", "line-chart");
        child.put("parentId", "el_page");
        root.putArray("elements").add(child);
        schema.putArray("elements").add(root);
        ObjectNode map = schema.putObject("elementsMap");
        map.set("el_page", root.deepCopy());
        map.set("el_chart", child.deepCopy());

        ValidationResult result = validator.validate(schema);

        assertThat(result.getErrors())
                .noneMatch(issue -> issue.getMessage() != null
                        && issue.getMessage().contains("页面结构扁平"));
    }
}
