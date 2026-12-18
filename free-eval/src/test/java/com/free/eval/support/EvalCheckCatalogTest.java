package com.free.eval.support;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EvalCheckCatalogTest {

    @Test
    void describesKnownChecksWithCategoryAndAdvice() {
        assertThat(EvalCheckCatalog.describe("sse"))
                .containsEntry("label", "生成失败（模型没有返回结果）")
                .containsEntry("category", "generation")
                .containsKey("advice");
        assertThat(EvalCheckCatalog.describe("parseOk")).containsEntry("category", "parse");
        assertThat(EvalCheckCatalog.describe("validated")).containsEntry("category", "structure");
        assertThat(EvalCheckCatalog.describe("hasDataSource")).containsEntry("category", "data");
        assertThat(EvalCheckCatalog.describe("applySmoke")).containsEntry("category", "apply");
    }

    @Test
    void unknownCodeKeepsItsCodeAndIsMarkedUnknown() {
        assertThat(EvalCheckCatalog.describe("brandNewCheck"))
                .containsEntry("code", "brandNewCheck")
                .containsEntry("label", "brandNewCheck")
                .containsEntry("category", "unknown")
                .doesNotContainKey("advice");
    }

    @Test
    void generationCategoryCoversOnlyNoPageProducedCodes() {
        assertThat(EvalCheckCatalog.isGenerationFailure(List.of("sse"))).isTrue();
        assertThat(EvalCheckCatalog.isGenerationFailure(List.of("parseOk"))).isTrue();
        assertThat(EvalCheckCatalog.isGenerationFailure(List.of("truncated"))).isTrue();
        assertThat(EvalCheckCatalog.isGenerationFailure(List.of("validated"))).isFalse();
        assertThat(EvalCheckCatalog.isParseFailure(List.of("parseOk"))).isTrue();
        assertThat(EvalCheckCatalog.isParseFailure(List.of("sse"))).isFalse();
    }

    @Test
    void dictionaryContainsAllUsableChecks() {
        assertThat(EvalCheckCatalog.dictionary()).containsKeys(
                "sse", "parseOk", "schema", "validated", "errors", "truncated",
                "hasDataSource", "forbidInventedApis", "applySmoke");
    }
}
