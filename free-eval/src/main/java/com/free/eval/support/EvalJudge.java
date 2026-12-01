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

    /** 判定输入：生成结果 + 用例期望 + 判据 + 能力规则 */
    public record Input(Map<String, Object> run, JsonNode expect, JsonNode policy,
                        List<String> apiUrlPrefixes, JsonNode capabilityRules) {

        /**
         * 兼容旧调用方（不传能力规则 = 本次不判能力断言）。
         * <p>
         * 保留这个重载是为了让单测与交叉验证可以只关心判定本身；
         * 但**正式评测必须走全参构造** —— 少了能力规则，
         * {@code expect.capabilities} 又会回到"零结果"的老路上。
         */
        public Input(Map<String, Object> run, JsonNode expect, JsonNode policy,
                     List<String> apiUrlPrefixes) {
            this(run, expect, policy, apiUrlPrefixes, null);
        }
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

        // ---- 能力标签（L3）----
        // 这些名字是 cap:<label>，既不在 usableChecks 白名单（→ soft，不影响可用率），
        // 也不匹配 REQUIREMENT_PREFIXES（→ 不计入需求符合率）。所以接入它
        // **一格既有指标都不会动**，只是把"静默丢弃"变成"有记录"。
        issues.addAll(capabilityIssues(expect, input.capabilityRules(), facts, policy));
        return issues;
    }

    /**
     * 用例声明的能力标签 → 检查项。
     * <p>
     * 三种情况分开处理（细节见 {@link CapabilityChecks}）：没声明 → 无结果；
     * 标签没配规则 → 判失败并说明是配置问题；规则整体读不到 → 一条整体提示
     * （不逐标签报，否则 11 条用例会刷出几十行配置告警，把真问题淹掉）。
     */
    private static List<Issue> capabilityIssues(JsonNode expect, JsonNode capabilityRules,
                                                SchemaFacts facts, JsonNode policy) {
        List<Issue> issues = new ArrayList<>();
        JsonNode declared = expect.get("capabilities");
        boolean hasDeclared = declared != null && declared.isArray() && !declared.isEmpty();
        if (!hasDeclared) {
            return issues;
        }
        if (capabilityRules == null || !capabilityRules.isObject() || capabilityRules.isEmpty()) {
            // 规则读不到是**评测环境**的问题，不是这条用例的问题。
            // 用一条独立名字提示，避免被误读成"这个用例的能力不合格"。
            issues.add(issue("capabilities", false,
                    "能力规则不可用，本次未判能力断言（用例声明了 "
                            + declared.size() + " 个能力标签）", policy));
            return issues;
        }
        for (CapabilityChecks.Result result : CapabilityChecks.evaluate(expect, capabilityRules, facts)) {
            issues.add(issue(CapabilityChecks.nameOf(result.label()), result.ok(),
                    result.detail(), policy));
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

    /**
     * 需求类检查项的**名字前缀**（与 {@link ExpectAssertions#translate} 的输出一一对应）。
     * <p>
     * <b>为什么需要单独一个口径</b>：{@code usable} 只回答"这页能不能打开"，
     * 它把需求类断言全划成 soft（资源名不该决定页面能不能用，这是刻意的）。
     * 后果是「接口、变量、字段全丢掉的页面」照样算可用 —— 实测 P2-G01
     * 丢了 10 条预期（3 个接口 + 1 个变量 + 6 个字段），{@code usable=true}。
     * 于是"准不准"从来没被度量过，看板上的数字再准也回答不了这个问题。
     * <p>
     * 这里单独统计「需求符合率」：分母是 expect 派生的全部断言，分子是其中通过的条数。
     * 它**不改变** {@code usable} / {@code schemaValid} 的语义，只是多给一个数。
     */
    private static final Set<String> REQUIREMENT_PREFIXES = Set.of(
            "type:", "anyType:", "forbidden:", "child:", "series:", "forbiddenSeries:",
            "style:", "api:", "field:", "var:", "ds:", "dict:");

    /** 无前缀的需求类检查项（来自 expect 的数量与编造类断言） */
    private static final Set<String> REQUIREMENT_EXACT = Set.of(
            "minDataCards", "maxDataCards", "minTableColumns", "maxTableColumns",
            "minSelectOptions", "maxChartGrids", "forbidInventedApis");

    /**
     * 这条检查项是否属于「需求符合率」。
     * <p>
     * 只认 {@code expect} 派生出来的断言 —— 运行时事实（parseOk/validated/errors）、
     * 无条件绑定检查（hasDataSource/dataBinding）与渲染烟测都不算：
     * 它们度量的是"页面合法不合法"，不是"有没有按需求做"。
     */
    public static boolean isRequirementCheck(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        if (REQUIREMENT_EXACT.contains(name)) {
            return true;
        }
        for (String prefix : REQUIREMENT_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    public static String severityOf(String name, JsonNode policy) {
        return usableChecks(policy).contains(name) ? "hard" : "soft";
    }
}
