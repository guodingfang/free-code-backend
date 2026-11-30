package com.free.ai.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.ai.validation.ValidationIssue;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 问题签名。
 * <p>
 * 这一层的价值全在"跨生成稳定"：同一个属性错三次，必须产生同一个字符串。
 * 元素 id 是模型每次随机生成的（{@code el_3} 下一次可能叫 {@code card_a1}），
 * 所以签名里绝不能出现 id —— 出现一次，"哪个属性总出错"这条聚合就永久失效。
 */
class IssueSignaturesTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private JsonNode json(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode schema() {
        return json("""
                {
                  "elementsMap": {
                    "el_3": {"type": "ChartPro", "config": {"props": {"grids": {}}}},
                    "card_a1": {"type": "DataCard", "config": {"props": {"level": "2"}}}
                  },
                  "elements": [
                    {"id": "root", "type": "PageContainer", "elements": [
                      {"id": "el_3", "type": "ChartPro"}
                    ]}
                  ]
                }
                """);
    }

    private ValidationIssue issue(String code, String path, String elementId) {
        return ValidationIssue.builder().code(code).path(path).elementId(elementId).build();
    }

    @Test
    void signatureUsesComponentTypeNotElementId() {
        String signature = IssueSignatures.of(schema(),
                issue("PROP_TYPE", "/elementsMap/el_3/config/props/grids", "el_3"));
        assertThat(signature).isEqualTo("PROP_TYPE|ChartPro|config.props.grids");
    }

    /** 同一个属性换一个 id 再来一次，必须得到同一个签名 —— 这是规则的立足点 */
    @Test
    void samePropWithDifferentElementIdProducesSameSignature() {
        String first = IssueSignatures.of(schema(),
                issue("PROP_TYPE", "/elementsMap/el_3/config/props/grids", "el_3"));
        String second = IssueSignatures.of(schema(),
                issue("UNKNOWN_PROP", "/elementsMap/card_a1/config/props/level", "card_a1"));

        assertThat(first).isEqualTo("PROP_TYPE|ChartPro|config.props.grids");
        assertThat(second).isEqualTo("UNKNOWN_PROP|DataCard|config.props.level");
    }

    /** 元素自身没有 id 时从路径里取，不能因此丢掉样本 */
    @Test
    void derivesElementIdFromPathWhenIssueHasNone() {
        String signature = IssueSignatures.of(schema(),
                issue("PROP_TYPE", "/elementsMap/el_3/config/props/grids", null));
        assertThat(signature).isEqualTo("PROP_TYPE|ChartPro|config.props.grids");
    }

    /** 顶层 props（没有 config 前缀）也要保留前缀，两种位置语义不同 */
    @Test
    void keepsTopLevelPropsPrefix() {
        JsonNode schema = json("""
                {"elementsMap": {"x1": {"type": "TablePro", "props": {"pageSize": "10"}}}}
                """);
        assertThat(IssueSignatures.of(schema, issue("PROP_TYPE", "/elementsMap/x1/props/pageSize", "x1")))
                .isEqualTo("PROP_TYPE|TablePro|props.pageSize");
    }

    /** 只维护 elements 的 schema：从树里反查类型 */
    @Test
    void fallsBackToElementsTreeForType() {
        JsonNode schema = json("""
                {"elements": [{"id": "root", "type": "PageContainer", "elements": [
                  {"id": "c9", "type": "ChartPro"}
                ]}]}
                """);
        assertThat(IssueSignatures.of(schema, issue("PROP_TYPE", "/elementsMap/c9/config/props/x", "c9")))
                .isEqualTo("PROP_TYPE|ChartPro|config.props.x");
    }

    /** 查不到类型时退化成 "?" 而不是丢弃：宁可类型未知，也不要让样本消失 */
    @Test
    void unknownTypeDegradesToQuestionMark() {
        assertThat(IssueSignatures.of(null, issue("PROP_TYPE", "/elementsMap/zz/config/props/a", "zz")))
                .isEqualTo("PROP_TYPE|?|config.props.a");
    }

    /** 不可自动学规则的码一律不收 —— 这是「不让机器自动改写生成行为」的边界 */
    @Test
    void ignoresCodesOutsideTheWhitelist() {
        List<String> signatures = IssueSignatures.of(schema(), List.of(
                issue("SCHEMA_SHAPE", "/elements", null),
                issue("CHILD_TYPE", "/elementsMap/el_3", "el_3"),
                issue("ELEMENT_ID", "/elementsMap/x", null)));
        assertThat(signatures).isEmpty();
    }

    @Test
    void dedupesAndKeepsOrder() {
        List<String> signatures = IssueSignatures.of(schema(), List.of(
                issue("PROP_TYPE", "/elementsMap/el_3/config/props/grids", "el_3"),
                issue("PROP_TYPE", "/elementsMap/el_3/config/props/grids", "el_3"),
                issue("UNKNOWN_PROP", "/elementsMap/card_a1/config/props/level", "card_a1")));
        assertThat(signatures).containsExactly(
                "PROP_TYPE|ChartPro|config.props.grids",
                "UNKNOWN_PROP|DataCard|config.props.level");
    }

    @Test
    void truncatedAtTwenty() {
        ValidationIssue[] many = new ValidationIssue[25];
        for (int i = 0; i < many.length; i++) {
            many[i] = issue("PROP_TYPE", "/elementsMap/el_3/config/props/p" + i, "el_3");
        }
        assertThat(IssueSignatures.of(schema(), List.of(many))).hasSize(20);
    }

    /** errors 与 warnings 两组都要收：PROP_TYPE 是 warning，漏了就永远学不到 */
    @Test
    void collectsFromBothErrorsAndWarnings() {
        List<String> signatures = IssueSignatures.of(schema(),
                List.of(issue("PROP_TYPE", "/elementsMap/el_3/config/props/grids", "el_3")),
                List.of(issue("UNKNOWN_PROP", "/elementsMap/card_a1/config/props/level", "card_a1")));
        assertThat(signatures).hasSize(2);
    }

    @Test
    void missingPathProducesNothing() {
        assertThat(IssueSignatures.of(schema(), List.of(issue("PROP_TYPE", null, "el_3")))).isEmpty();
        assertThat(IssueSignatures.of(schema(),
                List.of(issue(null, "/elementsMap/el_3/config/props/x", "el_3")))).isEmpty();
    }

    /** 单条入口也要能直接判空 —— 挖取侧会按单条调 */
    @Test
    void singleIssueEntryPointReturnsNullWhenNotTracked() {
        assertThat(IssueSignatures.of(schema(), issue("CHILD_TYPE", "/elementsMap/el_3", "el_3"))).isNull();
    }
}
