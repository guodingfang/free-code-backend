package com.free.eval.support;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * 把用例声明的 {@code capabilities} 真的判一遍。
 * <p>
 * <b>为什么需要这个类</b>：{@code expect.capabilities} 写在题库里已经很久了
 * （当前生效的 11 条用例**全部**声明了它），但 {@link ExpectAssertions#translate}
 * 从来没有为它生成过任何一条 check —— 不是"记录成观察项"，是**零结果、静默丢弃**。
 * 于是「11 条题全通过」这个结论里，能力断言一条都没跑。
 * <p>
 * <b>为什么一个标签只出一条结果</b>：一个能力标签在规则里对应 N 条 check
 * （如 {@code trend} = hasSeriesType + forbidSeriesType）。若把每条 check 单独暴露，
 * 「trend 没过」会显示成两行、"过了"也显示成两行，而不同标签的 check 数不一样
 * （trend 2 条、minimal 1 条），按行计分等于给标签分配了不同权重。
 * 这里聚合成**每个标签 1 票**：{@code ok} 取全部通过，{@code detail} 说清 N/M 与第一条失败原因。
 *
 * <h3>三个 "没判成" 的情况要分开</h3>
 * <ol>
 *   <li>用例没声明 capabilities → 不产出结果（这是正常的，不是问题）；</li>
 *   <li>声明了但规则里没有这个标签 → 判失败并说明是**配置问题**（拼写错误 / 未配置）；
 *       静默跳过正是这次要修的 bug，所以不能"没规则就当没看见"；</li>
 *   <li>整份规则读不到 → 由调用方产出一条整体提示，而不是逐标签报错（否则 11 条用例
 *       会刷出几十行"配置问题"，把真正的问题淹掉）。</li>
 * </ol>
 */
public final class CapabilityChecks {

    /**
     * 一个能力标签的判定结果。
     *
     * @param label  标签名（如 {@code trend}）
     * @param ok     该标签下所有 check 是否全过
     * @param detail 一句话说明：通过数 / 总数 + 第一条失败的原因
     */
    public record Result(String label, boolean ok, String detail) {
    }

    private CapabilityChecks() {
    }

    /**
     * 判定用例声明的全部能力标签。
     *
     * @param expect 用例的 expect 块（读 {@code capabilities}）
     * @param rules  能力规则 {@code {capability: {checks: [...]}}}；为空时返回空列表
     *               （「规则不可用」由调用方统一提示，不在这里逐条报）
     * @param facts  从 schema 提取的事实
     */
    public static List<Result> evaluate(JsonNode expect, JsonNode rules, SchemaFacts facts) {
        List<Result> results = new ArrayList<>();
        if (expect == null || rules == null || !rules.isObject() || rules.isEmpty()) {
            return results;
        }
        JsonNode declared = expect.get("capabilities");
        if (declared == null || !declared.isArray() || declared.isEmpty()) {
            return results;
        }
        for (JsonNode node : declared) {
            String label = node.asText("").trim();
            if (label.isEmpty()) {
                continue;
            }
            results.add(evaluateOne(label, rules, facts));
        }
        return results;
    }

    private static Result evaluateOne(String label, JsonNode rules, SchemaFacts facts) {
        JsonNode rule = rules.get(label);
        if (rule == null || rule.isNull()) {
            // 明确的配置问题。文字里要写清"不是页面的问题"，
            // 否则看板上它会被当成一次真实的生成失败。
            return new Result(label, false,
                    "能力规则里没有「" + label + "」这个标签（规则未配置或标签拼写不一致）；"
                            + "这不代表页面不合格");
        }
        JsonNode checks = rule.get("checks");
        if (checks == null || !checks.isArray() || checks.isEmpty()) {
            return new Result(label, false,
                    "能力规则里「" + label + "」没有配置任何检查项");
        }
        List<CapabilityRuleEngine.Check> results = CapabilityRuleEngine.run(checks, facts);
        int passed = 0;
        String firstFailure = null;
        for (CapabilityRuleEngine.Check check : results) {
            if (check.ok()) {
                passed++;
            } else if (firstFailure == null) {
                firstFailure = check.detail();
            }
        }
        boolean ok = passed == results.size();
        String detail = ok
                ? passed + "/" + results.size() + " 通过"
                : passed + "/" + results.size() + " 通过；首个失败：" + firstFailure;
        return new Result(label, ok, detail);
    }

    /**
     * 能力标签的检查项名字。
     * <p>
     * 前缀 {@code cap:} 是刻意的，它同时满足三件事：
     * <ul>
     *   <li>不进 {@code usableChecks} 白名单 → severity=soft，**不影响可用率**；</li>
     *   <li>不匹配 {@code REQUIREMENT_PREFIXES} → **不计入需求符合率**，
     *       现有指标口径一格不动；</li>
     *   <li>前缀可枚举 → 以后若要单独算「能力符合率」，按它筛就行，
     *       不必回头改历史数据。</li>
     * </ul>
     */
    public static String nameOf(String label) {
        return "cap:" + label;
    }
}
