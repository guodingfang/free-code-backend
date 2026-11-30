package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 判据里「哪些检查项算结构合法 / 算可用」的读取口径。
 * <p>
 * 这两个集合过去有两个来源：库里存了一份（{@code ai_eval_policy.schemaChecks}），
 * 代码里又写死了一份（{@link EvalJudge#isSchemaCheck}）。结果是**库改了没有任何效果**，
 * 而改库的人以为改生效了 —— 这比没有这个字段更糟，因为它提供了虚假的可控感。
 * <p>
 * 现在统一走这里：库里有就用库里的，没有才回退到代码默认值。
 * 回退不是妥协：判据第一次初始化时就是没有这些字段的，那时必须有个能跑的默认。
 */
public final class PolicyChecks {

    /** 与 {@link EvalJudge#isSchemaCheck} 的代码默认保持同一套 */
    private static final Set<String> DEFAULT_SCHEMA_CHECKS = Set.of(
            "parseOk", "schema", "validated", "errors", "truncated");

    private PolicyChecks() {
    }

    /**
     * 构成「结构合法」的检查项。
     * <p>
     * 空数组与缺失都回退到默认：判据页面某次保存时漏传了这个字段，
     * 不应该让所有用例突然都判成"结构不合法"。
     */
    public static Set<String> schemaChecks(JsonNode policy) {
        return read(policy, "schemaChecks", DEFAULT_SCHEMA_CHECKS);
    }

    /**
     * 允许不可用的用例 id（已知问题豁免）。
     * <p>
     * 语义是「这些用例失败不算回退」：它们会被从可用率的分母里剔除，
     * 而不是「判成可用」。两者的区别很关键 —— 前者是"这次不算数"，
     * 后者是"假装它好了"，后者会污染趋势。
     */
    public static Set<String> allowedUnusableCases(JsonNode policy) {
        return read(policy, "allowedUnusableCases", Set.of());
    }

    private static Set<String> read(JsonNode policy, String field, Set<String> fallback) {
        if (policy == null) {
            return fallback;
        }
        JsonNode node = policy.path(field);
        if (!node.isArray() || node.isEmpty()) {
            return fallback;
        }
        Set<String> result = new LinkedHashSet<>();
        node.forEach(item -> {
            if (item != null && !item.asText("").isBlank()) {
                result.add(item.asText().trim());
            }
        });
        return result.isEmpty() ? fallback : result;
    }
}
