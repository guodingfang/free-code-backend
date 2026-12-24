package com.free.ai.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.client.knowledge.ComponentContractProvider;
import com.free.ai.client.page.PageResourceClient;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 数据组件绑定了 API 但缺字段映射时的报错口径。
 * <p>
 * 动态列/脚本系列是真实页面的主流写法（46 页里 119 个 ChartPro 全部 gridsScript、30 张表
 * columnsScript），不能因为它们没有静态 grids/columns 就判成空壳、触发一轮整页修复。
 */
class PageSchemaValidatorDataMappingTest {

    private final AiJson aiJson = new AiJson();
    private final ComponentContractProvider contractProvider = mock(ComponentContractProvider.class);
    private final PageResourceClient resourceClient = mock(PageResourceClient.class);

    private PageSchemaValidator validator() {
        ComponentCatalogProvider catalogProvider = () -> {
            ArrayNode catalog = aiJson.mapper().createArrayNode();
            catalog.addObject().put("type", "PageContainer")
                    .set("childTypes", aiJson.mapper().createArrayNode()
                            .add("ChartPro").add("TablePro").add("SearchForm"));
            catalog.addObject().put("type", "ChartPro");
            catalog.addObject().put("type", "TablePro");
            catalog.addObject().put("type", "SearchForm")
                    .set("childTypes", aiJson.mapper().createArrayNode().add("Input").add("Button"));
            catalog.addObject().put("type", "Input");
            catalog.addObject().put("type", "Button");
            return catalog;
        };
        when(resourceClient.snapshot()).thenReturn(new PageResourceClient.ResourceSnapshot(
                true, Set.of(), true, Set.of(), true, Set.of(), true, Set.of()));
        return new PageSchemaValidator(catalogProvider, contractProvider, resourceClient,
                new ComponentPropsChecker(contractProvider));
    }

    private ObjectNode schemaWith(JsonNode element, String id) {
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageName", "测试页");
        schema.putObject("apis").putObject("api_a").put("url", "/api/x/a");
        ObjectNode root = aiJson.mapper().createObjectNode();
        root.put("id", "root");
        root.put("type", "PageContainer");
        ObjectNode copy = ((ObjectNode) element).deepCopy();
        copy.put("id", id);
        copy.put("parentId", "root");
        root.putArray("elements").add(copy);
        schema.putArray("elements").add(root);
        ObjectNode map = schema.putObject("elementsMap");
        map.set("root", root.deepCopy());
        map.set(id, copy.deepCopy());
        return schema;
    }

    private ObjectNode chart(String... props) {
        ObjectNode chart = aiJson.mapper().createObjectNode();
        chart.put("type", "ChartPro");
        ObjectNode config = chart.putObject("config");
        config.putObject("api").put("apiId", "api_a");
        ObjectNode p = config.putObject("props");
        p.put("xField", "timeAxis");
        for (int i = 0; i + 1 < props.length; i += 2) {
            p.put(props[i], props[i + 1]);
        }
        return chart;
    }

    private ObjectNode table(String... props) {
        ObjectNode table = aiJson.mapper().createObjectNode();
        table.put("type", "TablePro");
        ObjectNode config = table.putObject("config");
        config.putObject("api").put("apiId", "api_a");
        ObjectNode p = config.putObject("props");
        for (int i = 0; i + 1 < props.length; i += 2) {
            p.put(props[i], props[i + 1]);
        }
        return table;
    }

    @Test
    void acceptsChartWithGridsScriptOnly() {
        ObjectNode schema = schemaWith(chart("gridsScript", "return [{series:[{field:'v'}]}];"), "chart");

        ValidationResult result = validator().validate(schema);

        assertThat(result.getErrors()).noneMatch(issue -> "MISSING_DATA_MAPPING".equals(issue.getCode()));
    }

    @Test
    void acceptsTableWithColumnsScriptOnly() {
        ObjectNode schema = schemaWith(table("columnsScript", "return [{title:'日期',field:'d'}];"), "tbl");

        ValidationResult result = validator().validate(schema);

        assertThat(result.getErrors()).noneMatch(issue -> "MISSING_DATA_MAPPING".equals(issue.getCode()));
    }

    @Test
    void stillReportsChartWithApiButNoMappingAtAll() {
        ObjectNode schema = schemaWith(chart("dataField", ""), "chart");

        ValidationResult result = validator().validate(schema);

        assertThat(result.getErrors())
                .anyMatch(issue -> "MISSING_DATA_MAPPING".equals(issue.getCode()));
    }

    /**
     * slots 里的元素（SearchForm 的 extra 操作按钮）也在 elementsMap 里；
     * 校验统计「树里的元素」时必须包含 slots，否则会把它们误报成「未出现在 elements 树中」。
     */
    @Test
    void slotElementsArePartOfTheTree() {
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageName", "测试页");
        ObjectNode root = aiJson.mapper().createObjectNode();
        root.put("id", "root");
        root.put("type", "PageContainer");
        ObjectNode form = aiJson.mapper().createObjectNode();
        form.put("id", "sf");
        form.put("type", "SearchForm");
        form.put("parentId", "root");
        form.putArray("elements");
        ObjectNode button = aiJson.mapper().createObjectNode();
        button.put("id", "btn_prev");
        button.put("type", "Button");
        button.put("parentId", "sf");
        ObjectNode slot = aiJson.mapper().createObjectNode();
        slot.put("name", "extra");
        slot.putArray("elements").add(button);
        form.putArray("slots").add(slot);
        root.putArray("elements").add(form);
        schema.putArray("elements").add(root);
        ObjectNode map = schema.putObject("elementsMap");
        map.set("root", root.deepCopy());
        map.set("sf", form.deepCopy());
        map.set("btn_prev", button.deepCopy());

        ValidationResult result = validator().validate(schema);

        // slot 里的元素是页面真实元素，不该被判成 elementsMap 孤儿
        assertThat(result.getErrors())
                .noneMatch(issue -> "ELEMENT_ID".equals(issue.getCode()));
        assertThat(result.getErrors())
                .noneMatch(issue -> "MISSING_DATA_MAPPING".equals(issue.getCode()));
    }
}
