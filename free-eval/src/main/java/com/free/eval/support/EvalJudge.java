package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 判定一份生成结果，产出与历史看板同格式的检查项。
 * <p>
 * 为什么要有这一层、而不是直接在执行器里 if-else：判定是评测的**语义核心**，
 * 它必须能被单测覆盖、能被交叉验证、能被 review。执行器只负责"取数、调模型、写库"，
 * 判定逻辑放进去就变成不可测的一团。
 * <p>
 * 这里的检查项名字与历史脚本完全一致（{@code parseOk} / {@code type:X} / {@code ds:code} …），
 * 因此看板、归因、回归对比都不需要知道"判定已经换成 Java 了"。
 * <p>
 * ⚠️ severity 由判据（{@code ai_eval_policy.usableChecks}）决定，不在代码里写死：
 * 哪些检查项算"页面可用"是会变的，改口径不该改代码。
 */
public final class EvalJudge {

    /** 一条检查项：与历史看板同构 */
    public record Issue(String name, boolean ok, String detail, String severity) {
    }

    /** 判定输入：生成结果 + 用例期望 + 判据 */
    public record Input(Map<String, Object> run, JsonNode expect, JsonNode policy,
                        List<String> apiUrlPrefixes) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private EvalJudge() {
    }

    /**
     * 执行判定。
     *
     * @return 检查项列表；顺序与历史一致（运行时事实 → 绑定 → 结构 → 资源 → 结构关系）
     */
    public static List<Issue> judge(Input input) {
        List<Issue> issues = new ArrayList<>();
        Map<String, Object> run = input.run();
        JsonNode expect = input.expect() == null ? MAPPER.createObjectNode() : input.expect();
        JsonNode policy = input.policy();

        @SuppressWarnings("unchecked")
        JsonNode done = (JsonNode) run.get("done");
        Object error = run.get("error");

        // ---- 运行时事实（不来自 schema）----
        if (error != null) {
            issues.add(issue("sse", false, String.valueOf(error), policy));
            return issues;
        }
        if (done == null) {
            issues.add(issue("sse", false, "没有收到 done 事件", policy));
            return issues;
        }
        JsonNode result = done.path("result");
        JsonNode schema = result.get("schema");
        boolean parseOk = result.path("parseOk").asBoolean(false);
        issues.add(issue("parseOk", parseOk, "parseOk=" + parseOk, policy));
        if (schema == null || !schema.isObject()) {
            issues.add(issue("schema", false, "result.schema 为空", policy));
            return issues;
        }
        boolean validated = result.path("validated").asBoolean(false);
        issues.add(issue("validated", validated, "validated=" + validated, policy));

        JsonNode validation = result.path("validation");
        int errorCount = validation.path("errors").isArray() ? validation.path("errors").size() : 0;
        int maxErrors = expect.path("maxErrors").isMissingNode() ? 0 : expect.path("maxErrors").asInt(0);
        issues.add(issue("errors", errorCount <= maxErrors,
                "errors=" + errorCount + ", max=" + maxErrors, policy));

        int warningCount = validation.path("warnings").isArray() ? validation.path("warnings").size() : 0;
        int maxWarnings = maxWarnings(expect, policy);
        issues.add(issue("warnings", warningCount <= maxWarnings,
                "warnings=" + warningCount + ", max=" + maxWarnings, policy));

        boolean truncated = done.path("truncated").asBoolean(false);
        issues.add(issue("truncated", !truncated, "truncated=" + truncated, policy));

        // ---- 结构类断言：走统一的事实 + 动词，与交叉验证用的是同一条路径 ----
        SchemaFacts facts = SchemaFacts.of(schema);
        facts.markDataComponents(dataComponentTypes(policy));
        facts.setRawPayloadText(done.toString());

        issues.add(issue(ExpectAssertions.HAS_DATA_SOURCE, ExpectAssertions.hasDataSource(facts).ok(),
                ExpectAssertions.hasDataSource(facts).detail(), policy));
        if (facts.dataComponents() > 0) {
            issues.add(issue(ExpectAssertions.DATA_BINDING, ExpectAssertions.dataBinding(facts).ok(),
                    ExpectAssertions.dataBinding(facts).detail(), policy));
        }

        for (ExpectAssertions.NamedCheck named : ExpectAssertions.translate(expect, input.apiUrlPrefixes())) {
            List<CapabilityRuleEngine.Check> checked = CapabilityRuleEngine.run(single(named.check()), facts);
            CapabilityRuleEngine.Check first = checked.isEmpty()
                    ? new CapabilityRuleEngine.Check(named.name(), false, "未产出结果")
                    : checked.get(0);
            issues.add(issue(named.name(), first.ok(), first.detail(), policy));
        }
        return issues;
    }

    private static JsonNode single(JsonNode check) {
        var array = MAPPER.createArrayNode();
        array.add(check);
        return array;
    }

    private static Issue issue(String name, boolean ok, String detail, JsonNode policy) {
        return new Issue(name, ok, detail, severityOf(name, policy));
    }

    /**
     * 决定「页面是否可用」的检查项由判据给；没给就退回内置默认。
     * <p>
     * 白名单而不是黑名单：以后新增的检查项默认是观察项，
     * 不会因为忘了归类而悄悄收紧"可用"的判定。
     */
    public static Set<String> usableChecks(JsonNode policy) {
        Set<String> defaults = Set.of("sse", "parseOk", "schema", "validated", "errors", "truncated",
                "hasDataSource", "forbidInventedApis", "applySmoke");
        if (policy == null) {
            return defaults;
        }
        JsonNode checks = policy.path("usableChecks");
        if (!checks.isArray() || checks.isEmpty()) {
            return defaults;
        }
        Set<String> result = new java.util.LinkedHashSet<>();
        checks.forEach(node -> {
            if (!node.asText("").isBlank()) {
                result.add(node.asText());
            }
        });
        return result;
    }

    public static Set<String> dataComponentTypes(JsonNode policy) {
        JsonNode types = policy == null ? null : policy.path("dataComponentTypes");
        if (types == null || !types.isArray() || types.isEmpty()) {
            return ExpectAssertions.defaultDataComponentTypes();
        }
        Set<String> result = new java.util.LinkedHashSet<>();
        types.forEach(node -> {
            if (!node.asText("").isBlank()) {
                result.add(node.asText());
            }
        });
        return result;
    }

    public static int maxWarnings(JsonNode expect, JsonNode policy) {
        if (expect.hasNonNull("maxWarnings")) {
            return expect.path("maxWarnings").asInt();
        }
        Integer fromPolicy = policy == null ? null
                : (policy.hasNonNull("defaultMaxWarnings") ? policy.path("defaultMaxWarnings").asInt() : null);
        return fromPolicy == null ? 99 : fromPolicy;
    }

    /**
     * 这条检查项是否属于「结构合法性」。
     * <p>
     * 与「可用」是两个不同的口径：结构合法只说明编译得过，可用还要有数据来源、真渲染过。
     * 看板上的两个数就是按这个分组算的，混了就会出现「可用率低于结构通过率」这种自相矛盾。
     */
    public static boolean isSchemaCheck(String name) {
        return SCHEMA_CHECKS.contains(name);
    }

    /** 构成「结构合法」的检查项；可由判据覆盖，这里只作默认 */
    private static final Set<String> SCHEMA_CHECKS = Set.of(
            "parseOk", "schema", "validated", "errors", "truncated");

    public static String severityOf(String name, JsonNode policy) {
        return usableChecks(policy).contains(name) ? "hard" : "soft";
    }
}
