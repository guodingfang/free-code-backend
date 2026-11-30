package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 判据里两处「存了但没人读」的字段现在必须真的生效。
 * <p>
 * 这类字段比"没有这个字段"更糟：它给人一种"改库就能改行为"的可控感，
 * 而实际上改了完全没反应。人会以为是缓存、以为是没生效、最后放弃使用。
 */
class PolicyChecksTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(String raw) throws Exception {
        return mapper.readTree(raw);
    }

    // ------------------------------------------------------------------ schemaChecks

    @Test
    void schemaChecksComesFromPolicyWhenPresent() throws Exception {
        JsonNode policy = json("{\"schemaChecks\":[\"parseOk\",\"schema\"]}");
        assertThat(PolicyChecks.schemaChecks(policy)).containsExactly("parseOk", "schema");
    }

    /** 判据漏传这一项时不能突然"全部结构不合法"：回退到代码默认 */
    @Test
    void schemaChecksFallsBackToDefaults() throws Exception {
        assertThat(PolicyChecks.schemaChecks(json("{}")))
                .containsExactlyInAnyOrder("parseOk", "schema", "validated", "errors", "truncated");
        assertThat(PolicyChecks.schemaChecks(json("{\"schemaChecks\":[]}")))
                .containsExactlyInAnyOrder("parseOk", "schema", "validated", "errors", "truncated");
        assertThat(PolicyChecks.schemaChecks(null)).contains("parseOk");
    }

    /** 空白项要过滤掉，否则会多出一个永远匹配不上的检查名 */
    @Test
    void schemaChecksDropsBlankEntries() throws Exception {
        JsonNode policy = json("{\"schemaChecks\":[\"parseOk\",\"  \",\"schema\"]}");
        assertThat(PolicyChecks.schemaChecks(policy)).containsExactly("parseOk", "schema");
    }

    @Test
    void schemaChecksTrimsWhitespace() throws Exception {
        JsonNode policy = json("{\"schemaChecks\":[\" parseOk \"]}");
        assertThat(PolicyChecks.schemaChecks(policy)).containsExactly("parseOk");
    }

    // ------------------------------------------------------------------ allowedUnusableCases

    @Test
    void allowedUnusableCasesComesFromPolicy() throws Exception {
        JsonNode policy = json("{\"allowedUnusableCases\":[\"P2-G08\",\"P2-G10\"]}");
        assertThat(PolicyChecks.allowedUnusableCases(policy))
                .containsExactly("P2-G08", "P2-G10");
    }

    /** 空列表就是"没有豁免"，不能回退成某个默认名单 —— 那会让豁免永远删不掉 */
    @Test
    void emptyAllowedUnusableCasesMeansNoExemption() throws Exception {
        assertThat(PolicyChecks.allowedUnusableCases(json("{\"allowedUnusableCases\":[]}")))
                .isEmpty();
        assertThat(PolicyChecks.allowedUnusableCases(json("{}"))).isEmpty();
        assertThat(PolicyChecks.allowedUnusableCases(null)).isEmpty();
    }
}
