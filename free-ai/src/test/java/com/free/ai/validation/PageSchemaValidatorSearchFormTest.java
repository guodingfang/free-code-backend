package com.free.ai.validation;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.knowledge.ComponentCatalogProvider;
import com.free.ai.client.knowledge.ComponentContractProvider;
import com.free.ai.client.page.PageResourceClient;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 查询表单/首屏默认渲染的生成后校验（2026-12-23 山西 26 页训练）。
 */
class PageSchemaValidatorSearchFormTest {

    private final AiJson aiJson = new AiJson();
    private final ComponentContractProvider contractProvider = mock(ComponentContractProvider.class);
    private final PageResourceClient resourceClient = mock(PageResourceClient.class);
    private PageSchemaValidator validator;

    @BeforeEach
    void setUp() {
        ComponentCatalogProvider catalogProvider = aiJson.mapper()::createArrayNode;
        validator = new PageSchemaValidator(catalogProvider, contractProvider, resourceClient,
                new ComponentPropsChecker(contractProvider));
        when(resourceClient.snapshot()).thenReturn(new PageResourceClient.ResourceSnapshot(
                true, Set.of(), true, Set.of(), true, Set.of(), true, Set.of()));
    }

    @Test
    void missingSearchFormEventsIsWarning() {
        ValidationResult result = validator.validate(schema(false, "searchForm.searchTime", true, true));

        assertThat(codes(result.getWarnings())).contains("SEARCH_FORM_EVENTS_MISSING");
        assertThat(result.isValidated()).isTrue();
    }

    @Test
    void completeSearchFormAndFirstScreenProducesNoNewWarnings() {
        ValidationResult result = validator.validate(schema(true, "searchForm.searchTime", true, true));

        assertThat(codes(result.getWarnings())).doesNotContain(
                "SEARCH_FORM_EVENTS_MISSING", "SEARCH_FORM_FIELD_UNBOUND", "FIRST_SCREEN_NO_DATA");
    }

    @Test
    void unboundQueryFieldIsWarning() {
        ValidationResult result = validator.validate(schema(true, "searchTime", true, true));

        assertThat(codes(result.getWarnings())).contains("SEARCH_FORM_FIELD_UNBOUND");
    }

    @Test
    void missingQueryVariableDefaultAndNoAutoLoadIsWarning() {
        ValidationResult result = validator.validate(schema(true, "searchForm.searchTime", false, false));

        assertThat(codes(result.getWarnings())).contains("FIRST_SCREEN_NO_DATA");
    }

    @Test
    void autoLoadApiAloneSatisfiesFirstScreenCheck() {
        ValidationResult result = validator.validate(schema(true, "searchForm.searchTime", true, true));

        assertThat(codes(result.getWarnings())).doesNotContain("FIRST_SCREEN_NO_DATA");
    }

    private List<String> codes(List<ValidationIssue> issues) {
        return issues.stream().map(ValidationIssue::getCode).toList();
    }

    /**
     * 构造一份「一个 PageContainer 根 → SearchForm → 日期字段」的最小页面。
     */
    private ObjectNode schema(boolean withEvents, String formItemName,
                              boolean withVariableDefault, boolean withAutoLoadApi) {
        ObjectNode schema = aiJson.mapper().createObjectNode();
        schema.put("pageName", "基数管理");
        ObjectNode apis = schema.putObject("apis");
        ObjectNode listApi = apis.putObject("api_list");
        listApi.put("id", "api_list");
        listApi.put("url", "/api/newEnergyShanxi/list");
        listApi.put("autoLoad", withAutoLoadApi);

        ArrayNode variables = schema.putArray("variables");
        ObjectNode searchVar = variables.addObject();
        searchVar.put("name", "searchForm");
        searchVar.put("type", "object");
        if (withVariableDefault) {
            ObjectNode defaultValue = searchVar.putObject("defaultValue");
            defaultValue.putArray("searchTime").add("{{ date.offset(-1,'date') }}")
                    .add("{{ date.offset(-1,'date') }}");
        }

        ObjectNode root = element("root", "PageContainer", "");
        ObjectNode searchForm = element("sf", "SearchForm", "root");
        ObjectNode date = element("date", "DatePicker", "sf");
        ((ObjectNode) date.path("config").path("props")).putObject("formItem")
                .put("name", formItemName);
        if (withEvents) {
            ArrayNode events = ((ObjectNode) searchForm.get("config")).putArray("events");
            events.addObject().put("eventName", "onSearch")
                    .putArray("actions").addObject().put("type", "callApi");
            events.addObject().put("eventName", "onReset").putArray("actions")
                    .addObject().put("type", "resetVariable")
                    .putObject("params").putArray("paths").add("searchForm");
            ((ArrayNode) events.get(1).get("actions")).addObject().put("type", "callApi");
        }

        ObjectNode dateInMap = date.deepCopy();
        ObjectNode searchFormInMap = searchForm.deepCopy();
        searchFormInMap.putArray("elements").add(dateInMap);
        ObjectNode rootInMap = root.deepCopy();
        rootInMap.putArray("elements").add(searchFormInMap);
        searchForm.putArray("elements").add(date);
        root.putArray("elements").add(searchForm);

        schema.putArray("elements").add(root);
        ObjectNode map = schema.putObject("elementsMap");
        map.set("root", rootInMap);
        map.set("sf", searchFormInMap);
        map.set("date", dateInMap);
        return schema;
    }

    private ObjectNode element(String id, String type, String parentId) {
        ObjectNode element = aiJson.mapper().createObjectNode();
        element.put("id", id);
        element.put("type", type);
        element.put("parentId", parentId);
        ObjectNode config = element.putObject("config");
        config.putObject("props");
        return element;
    }
}
