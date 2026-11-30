package com.free.ai.support;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 评测侧归因：把「这条用例没过」翻译成「该往哪个方向改」。
 * <p>
 * 与 {@link GenMetricAttribution} 的分工：那边归因**线上每次生成**（依据 outcome + 校验错误码），
 * 这边归因**一次评测里的失败断言**（依据 check 名前缀）。
 * 两者桶名一致，页面才能把线上与离线放在同一张图里看。
 * <p>
 * 为什么按 check 名前缀归因：断言名本身就是"在测什么"的编码
 * （{@code type:} / {@code ds:} / {@code child:} / {@code applySmoke} …），
 * 这是现成的、无需额外标注的语义。前提是**命名规范不许乱改**——
 * 改前缀会静默改变归因结果，所以映射表集中在这里，改的时候一眼能看到影响面。
 */
public final class EvalCheckAttribution {

    private EvalCheckAttribution() {
    }

    /**
     * 一条失败断言属于哪个桶；无法归类返回 {@code null}。
     * <p>
     * 资源类判定在需求类之前：{@code hasDataSource} 失败看起来像"页面缺数据"，
     * 但根因往往是资源没绑/没同步，路由给资源维护方比让模型背锅更有用。
     */
    public static String of(String checkName) {
        if (checkName == null || checkName.isBlank()) {
            return null;
        }
        String name = checkName.trim();
        // 环境与上游
        if (name.equals("sse") || name.equals("runner")) {
            return GenMetricAttribution.TIMEOUT;
        }
        // 资源：数据源 / 字典 / 接口 / 字段 / 变量 / 选项来源 / 绑定
        if (name.startsWith("ds:") || name.startsWith("dict:") || name.startsWith("api:")
                || name.startsWith("field:") || name.startsWith("var:")
                || name.startsWith("metrics")
                || name.equals("hasDataSource") || name.equals("dataBinding")
                || name.equals("minSelectOptions") || name.equals("forbidInventedApis")) {
            return GenMetricAttribution.RESOURCE;
        }
        // 契约：属性类型 / 未知属性
        if (name.startsWith("prop:") || name.equals("contract")) {
            return GenMetricAttribution.CONTRACT;
        }
        // 需求覆盖与克制：要的组件/结构/系列有没有，多没多
        if (name.startsWith("type:") || name.startsWith("anyType:") || name.startsWith("forbidden:")
                || name.startsWith("child:") || name.startsWith("series:")
                || name.startsWith("forbiddenSeries:")
                || name.equals("minDataCards") || name.equals("maxDataCards")
                || name.equals("minTableColumns") || name.equals("maxTableColumns")
                || name.equals("maxChartGrids") || name.startsWith("style:")) {
            return GenMetricAttribution.REQUIREMENT;
        }
        // 结构合法性：解析 / schema / 校验
        if (name.equals("parseOk") || name.equals("schema") || name.equals("validated")
                || name.equals("errors") || name.equals("truncated")
                || name.startsWith("applySmoke")) {
            return GenMetricAttribution.STRUCTURE;
        }
        return null;
    }

    /**
     * 汇总一次 run 的失败归因。
     *
     * @param cases {@code ai_eval_runs.payload.schema.cases[]}，每项含
     *              {@code id} / {@code passed} / {@code usable} /
     *              {@code failedHardChecks[]}（优先）/ {@code failedChecks[]}（老数据兜底）
     */
    public static Map<String, Object> aggregate(JsonNode cases) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String bucket : GenMetricAttribution.BUCKETS) {
            counts.put(bucket, 0);
        }
        Map<String, Map<String, Integer>> evidence = new LinkedHashMap<>();
        int failedCases = 0;
        int requirementGapCases = 0;
        if (cases != null && cases.isArray()) {
            for (JsonNode item : cases) {
                // **只归因真正失败的用例**。
                // failedChecks 里混着 soft 观察项（api: / field: / metric: 这类"有则更好"的信号），
                // 拿它判断成败会出现「schema 2/2 全过、归因却说 2 条失败」的自相矛盾。
                if (isPassed(item)) {
                    // 但「可用且结构合法、需求却没做全」必须单独看见。
                    // 这类用例过去完全隐身：P2-G01 丢了 10 条断言（3 个接口 + 1 个变量 + 6 个字段），
                    // usable=true、归因里一条都没有 —— 于是"答错题"从来没进过改进队列。
                    // 它不叫"失败"（页面确实能用），叫"需求缺口"，两者处理方式不同。
                    if (requirementGap(item)) {
                        requirementGapCases++;
                        JsonNode observations = item.get("observations");
                        collectGap(item.path("id").asText(""), observations, counts, evidence);
                    }
                    continue;
                }
                JsonNode failed = item.has("failedHardChecks")
                        ? item.get("failedHardChecks") : item.get("failedChecks");
                if (failed == null || !failed.isArray() || failed.isEmpty()) {
                    // 判失败了但没有任何可归因的断言名：仍计一条失败，否则"失败数"对不上
                    failedCases++;
                    continue;
                }
                failedCases++;
                String caseId = item.path("id").asText("");
                for (JsonNode check : failed) {
                    String bucket = of(check.asText(null));
                    if (bucket == null) {
                        continue;
                    }
                    counts.merge(bucket, 1, Integer::sum);
                    evidence.computeIfAbsent(bucket, key -> new LinkedHashMap<>())
                            .merge(caseId + " · " + check.asText(), 1, Integer::sum);
                }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("failedCases", failedCases);
        // 需求缺口：页面通过门槛、但 expect 派生的断言没全过。
        // 与前两个数字并列，是因为"能用"与"做对"是两个问题，混成一个数就都答不清。
        result.put("requirementGapCases", requirementGapCases);
        result.put("counts", counts);
        Map<String, Object> topEvidence = new LinkedHashMap<>();
        evidence.forEach((bucket, items) -> topEvidence.put(bucket, topN(items, 5)));
        result.put("evidence", topEvidence);
        return result;
    }

    /** 该用例是否有需求缺口：有需求断言，且没全过 */
    private static boolean requirementGap(JsonNode item) {
        JsonNode requirement = item.path("requirementChecks");
        if (!requirement.isObject()) {
            return false;
        }
        int total = requirement.path("total").asInt(0);
        int passed = requirement.path("passed").asInt(0);
        return total > 0 && passed < total;
    }

    /** 把缺口断言按桶累计（与失败归因共用同一套桶名，才能放进同一张图） */
    private static void collectGap(String caseId, JsonNode observations,
                                   Map<String, Integer> counts,
                                   Map<String, Map<String, Integer>> evidence) {
        if (observations == null || !observations.isArray()) {
            return;
        }
        for (JsonNode check : observations) {
            String name = check.asText("");
            if (name.isBlank()) {
                continue;
            }
            String bucket = of(name);
            if (bucket == null) {
                continue;
            }
            counts.merge(bucket, 1, Integer::sum);
            evidence.computeIfAbsent(bucket, key -> new LinkedHashMap<>())
                    .merge(caseId + " · " + name, 1, Integer::sum);
        }
    }

    /**
     * 该用例是否算通过。
     * <p>
     * {@code passed}（结构合法）与 {@code usable}（用户能不能用）任一为 false 就算没通过——
     * 两者语义不同但都是"这次没达标"。老数据缺这两个字段时**按通过处理**：
     * 宁可少报，也不要凭空造出一堆归因。
     */
    private static boolean isPassed(JsonNode item) {
        boolean passed = !item.has("passed") || item.path("passed").asBoolean(true);
        boolean usable = !item.has("usable") || item.path("usable").asBoolean(true);
        return passed && usable;
    }

    private static List<Map<String, Object>> topN(Map<String, Integer> counter, int limit) {
        return counter.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(limit)
                .map(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("item", entry.getKey());
                    item.put("count", entry.getValue());
                    return item;
                })
                .toList();
    }
}
