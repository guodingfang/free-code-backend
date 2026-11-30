package com.free.eval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.eval.model.document.AiEvalRun;
import com.free.eval.repository.AiEvalRunRepository;
import com.free.eval.service.EvalRegressionService;
import com.free.eval.support.EvalJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 可用率回归实现：只读 {@code ai_eval_runs}，不依赖任何基线快照。
 * <p>
 * 一个必须处理好的细节：**旧 run 没有 {@code usable} 字段**（那时只有「业务断言全过」的 passed）。
 * 绝不能把「没有这个字段」当成「可用率 0」—— 那会在趋势图上画出断崖式的假下跌。
 * 这里把这类 run 的 usableRate 记为 null，并带 metricVersion，让前端知道该断线而不是画 0。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalRegressionServiceImpl implements EvalRegressionService {

    private final AiEvalRunRepository runRepository;
    private final EvalJson EvalJson;

    /**
     * 当前判据口径版本；与执行器 publish 时写的 metricVersion 对齐。
     * <p>
     * 4：新增 {@code requirementRate}（需求符合率）。<b>usableRate 的语义没有变</b>，
     * 但口径版本是一次性冻结的依据，凡是"新增了一个能决定结论的字段"就必须 bump ——
     * 否则升级前后会被画在同一条线上，而旧点里根本没有这个字段。
     * 代价是升级后第一次对比会返回 {@code crossMetricVersion=true}（不给 delta），
     * 这一次的"无法比较"是诚实的结果，不是故障。
     */
    private static final int CURRENT_METRIC_VERSION = 4;

    @Override
    public Map<String, Object> latest(int limit) {
        int size = Math.max(1, Math.min(limit, 50));
        List<AiEvalRun> runs = recentRuns();
        List<Map<String, Object>> points = new ArrayList<>();
        // 顺带把「本次可用的用例 id」按 runId 留下：上一版实现是按 runId 再回查一次库，
        // 等于把已经读到的 payload 扔掉重读 —— 多一次 IO 且容易出现「两次读到不同数据」。
        // measured 是这次**测了哪些**用例：判断退步必须两者都测过，
        // 只跑了几条调试时，未被测到的用例不能被当成"退步"（见下方注释）。
        Map<String, Set<String>> usableByRun = new LinkedHashMap<>();
        Map<String, Set<String>> measuredByRun = new LinkedHashMap<>();
        for (AiEvalRun run : runs) {
            if (points.size() >= size) {
                break;
            }
            Map<String, Object> point = point(run);
            if (point != null) {
                points.add(point);
                JsonNode schema = schemaOf(run);
                usableByRun.put(run.getRunId(), usableCaseIds(schema));
                measuredByRun.put(run.getRunId(), measuredCaseIds(schema));
            }
        }
        // 按时间正序（最早在前），前端可直接画折线
        points.sort((left, right) -> orEmpty(left.get("generatedAt"))
                .compareTo(orEmpty(right.get("generatedAt"))));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("points", points);
        result.put("metricVersion", CURRENT_METRIC_VERSION);
        if (points.isEmpty()) {
            result.put("latest", null);
            result.put("previous", null);
            result.put("delta", null);
            result.put("regressed", List.of());
            result.put("fixed", List.of());
            result.put("crossMetricVersion", false);
            return result;
        }

        Map<String, Object> latest = points.get(points.size() - 1);
        Map<String, Object> previous = points.size() >= 2 ? points.get(points.size() - 2) : null;
        result.put("latest", latest);
        result.put("previous", previous);

        if (previous == null) {
            result.put("delta", null);
            result.put("regressed", List.of());
            result.put("fixed", List.of());
            result.put("crossMetricVersion", false);
            return result;
        }

        // 两次口径不同 → 比率不可比，只给两个点，不给 delta
        boolean crossVersion = !String.valueOf(latest.get("metricVersion"))
                .equals(String.valueOf(previous.get("metricVersion")));
        result.put("crossMetricVersion", crossVersion);
        if (crossVersion) {
            result.put("delta", null);
            result.put("regressed", List.of());
            result.put("fixed", List.of());
            result.put("note", "相邻两次口径不同（metricVersion 变了），比率不可直接比较");
            return result;
        }

        // 任一侧没有可用率（旧口径 run）就不能算 delta：
        // 用 0 参与减法会得出「delta=0，没有变化」，而真相是「无法比较」。
        Object latestRateValue = latest.get("usableRate");
        Object previousRateValue = previous.get("usableRate");
        if (latestRateValue == null || previousRateValue == null) {
            result.put("delta", null);
            result.put("regressed", List.of());
            result.put("fixed", List.of());
            result.put("note", "相邻两次中至少一次没有可用率（旧口径 run），无法比较；"
                    + "跑一次新口径评测后即可对比");
            return result;
        }
        result.put("delta", round(asDouble(latestRateValue) - asDouble(previousRateValue)));

        Set<String> latestUsable = usableByRun.getOrDefault(
                String.valueOf(latest.get("runId")), new LinkedHashSet<>());
        Set<String> previousUsable = usableByRun.getOrDefault(
                String.valueOf(previous.get("runId")), new LinkedHashSet<>());
        Set<String> latestMeasured = measuredByRun.getOrDefault(
                String.valueOf(latest.get("runId")), new LinkedHashSet<>());
        Set<String> previousMeasured = measuredByRun.getOrDefault(
                String.valueOf(previous.get("runId")), new LinkedHashSet<>());

        // ⚠️ 只比「两次都测过」的用例。
        // 早期实现直接拿两个 usable 集合做差集，于是「上次测了 G07、这次只测了 G09」
        // 会把 G07 判成退步 —— 可它这次根本没被测。实测踩到过：跑一条调试用例，
        // 看板立刻标红「1 条用例退步」，而那次生成完全正常。
        // 这种误报的代价是红色失去意义：红了之后没人再看。
        Set<String> comparable = new LinkedHashSet<>(latestMeasured);
        comparable.retainAll(previousMeasured);

        List<String> regressed = new ArrayList<>();
        List<String> fixed = new ArrayList<>();
        for (String id : comparable) {
            boolean wasUsable = previousUsable.contains(id);
            boolean isUsable = latestUsable.contains(id);
            if (wasUsable && !isUsable) {
                regressed.add(id);
            } else if (!wasUsable && isUsable) {
                fixed.add(id);
            }
        }
        regressed.sort(String::compareTo);
        fixed.sort(String::compareTo);
        result.put("regressed", regressed);
        result.put("fixed", fixed);
        // 覆盖不一致时说清楚：这说明只是"部分用例被重跑"，结论只能按交集看
        result.put("comparableCases", comparable.size());
        result.put("partialComparison", !latestMeasured.equals(previousMeasured));
        if (!regressed.isEmpty()) {
            result.put("note", "退步 " + regressed.size() + " 条："
                    + String.join("、", regressed) + "（上次可用，这次不可用）");
        } else if (!latestMeasured.equals(previousMeasured)) {
            result.put("note", "两次跑的用例不同，只比较了共同测过的 "
                    + comparable.size() + " 条");
        }
        return result;
    }

    @Override
    public Map<String, Object> compare(String baselineRunId, String candidateRunId) {
        Map<String, Object> result = new LinkedHashMap<>();
        JsonNode baseline = schemaNode(baselineRunId);
        JsonNode candidate = schemaNode(candidateRunId);
        result.put("baselineRunId", baselineRunId);
        result.put("candidateRunId", candidateRunId);
        if (baseline == null || candidate == null) {
            result.put("comparable", false);
            result.put("note", baseline == null
                    ? "基线 run 不存在或 payload 损坏" : "候选 run 不存在或 payload 损坏");
            return result;
        }
        // 老 payload 没有 lessonMode：给 null 而不是 "auto"。
        // 那些 run 跑的时候还没有规则可注入，标成 auto 会让"两臂对比"看起来已经做过。
        result.put("baselineLessonMode", textOrNull(baseline, "lessonMode"));
        result.put("candidateLessonMode", textOrNull(candidate, "lessonMode"));
        result.put("baselineMetricVersion", baseline.path("metricVersion").asInt(1));
        result.put("candidateMetricVersion", candidate.path("metricVersion").asInt(1));

        // 只比两次都测过的用例。只跑了一部分时，没测到的不能算退步 ——
        // 这是上一版实现踩过的坑：跑一条调试用例，看板立刻标红"1 条用例退步"。
        Map<String, CasePoint> baseCases = casePoints(baseline);
        Map<String, CasePoint> candCases = casePoints(candidate);
        Set<String> comparable = new LinkedHashSet<>(baseCases.keySet());
        comparable.retainAll(candCases.keySet());
        if (comparable.isEmpty()) {
            result.put("comparable", false);
            result.put("note", "两次 run 没有共同测过的用例，无法对照");
            return result;
        }

        List<String> fixed = new ArrayList<>();
        List<String> regressed = new ArrayList<>();
        for (String id : comparable) {
            boolean wasUsable = baseCases.get(id).usable;
            boolean isUsable = candCases.get(id).usable;
            if (!wasUsable && isUsable) {
                fixed.add(id);
            } else if (wasUsable && !isUsable) {
                regressed.add(id);
            }
        }
        fixed.sort(String::compareTo);
        regressed.sort(String::compareTo);

        int baseUsable = 0;
        int candUsable = 0;
        int baseReqTotal = 0;
        int baseReqPassed = 0;
        int candReqTotal = 0;
        int candReqPassed = 0;
        for (String id : comparable) {
            if (baseCases.get(id).usable) {
                baseUsable++;
            }
            if (candCases.get(id).usable) {
                candUsable++;
            }
            baseReqTotal += baseCases.get(id).requirementTotal;
            baseReqPassed += baseCases.get(id).requirementPassed;
            candReqTotal += candCases.get(id).requirementTotal;
            candReqPassed += candCases.get(id).requirementPassed;
        }
        int size = comparable.size();
        result.put("comparable", true);
        result.put("comparableCases", size);
        result.put("baselineUsable", baseUsable);
        result.put("candidateUsable", candUsable);
        result.put("usableDelta", round((double) (candUsable - baseUsable) / size));
        result.put("fixed", fixed);
        result.put("regressed", regressed);
        // 需求符合率按**断言条数**聚合（与执行器同口径），不是按用例平均
        result.put("baselineRequirementRate",
                baseReqTotal == 0 ? null : round((double) baseReqPassed / baseReqTotal));
        result.put("candidateRequirementRate",
                candReqTotal == 0 ? null : round((double) candReqPassed / candReqTotal));
        if (baseReqTotal > 0 && candReqTotal > 0) {
            result.put("requirementDelta", round(
                    (double) candReqPassed / candReqTotal - (double) baseReqPassed / baseReqTotal));
        } else {
            result.put("requirementDelta", null);
        }
        result.put("verdict", verdictOf(fixed.size(), regressed.size()));
        return result;
    }

    /**
     * 两臂裁决。
     * <p>
     * 判据保守到近乎苛刻：有退步就直接判 {@code worse}，不因为"净胜"而放过 ——
     * 一条错规则会跟随之后**每一次**生成，而"多修好一条题"在 11 条题里只有 9pt。
     * 宁可错过一个有效改动，也不要引入一个回退。
     */
    private static String verdictOf(int fixed, int regressed) {
        if (regressed > 0) {
            return "worse";
        }
        if (fixed > 0) {
            return "effective";
        }
        return "no_effect";
    }

    /** 逐用例的关键结果（对照只需要这几项） */
    private record CasePoint(boolean usable, int requirementTotal, int requirementPassed) {
    }

    /** 取一个字符串字段；缺失/空白返回 null（不要用默认值冒充事实） */
    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        String value = node.path(field).asText("");
        return value.isBlank() ? null : value;
    }

    private static Map<String, CasePoint> casePoints(JsonNode schema) {
        Map<String, CasePoint> points = new LinkedHashMap<>();
        JsonNode cases = schema.path("cases");
        if (!cases.isArray()) {
            return points;
        }
        for (JsonNode item : cases) {
            String id = item.path("id").asText(null);
            if (!StringUtils.hasText(id)) {
                continue;
            }
            JsonNode requirement = item.path("requirementChecks");
            points.put(id, new CasePoint(
                    item.hasNonNull("usable") && item.path("usable").asBoolean(),
                    requirement.path("total").asInt(0),
                    requirement.path("passed").asInt(0)));
        }
        return points;
    }

    @Override
    public List<Map<String, Object>> cases(String runId) {
        List<Map<String, Object>> rows = new ArrayList<>();
        JsonNode schema = schemaNode(runId);
        if (schema == null) {
            return rows;
        }
        JsonNode cases = schema.path("cases");
        if (!cases.isArray()) {
            return rows;
        }
        for (JsonNode item : cases) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.path("id").asText(null));
            row.put("usable", item.hasNonNull("usable") ? item.path("usable").asBoolean() : null);
            row.put("schemaValid", item.hasNonNull("schemaValid")
                    ? item.path("schemaValid").asBoolean() : item.path("passed").asBoolean(false));
            row.put("observations", textList(item.path("observations")));
            row.put("failed", textList(item.path("failed")));
            // 硬失败（不含观察项）单独给：前端与归因都要用它判断「为什么不可用」。
            // 只给 failed 的话，usable=true 却带 2 条 failed，看起来像判定自相矛盾。
            // 老 run 没有这个字段时用 failed - observations 兜底。
            row.put("failedHardChecks", item.has("failedHardChecks")
                    ? textList(item.path("failedHardChecks"))
                    : hardOnly(item));
            row.put("renderStatus", item.path("renderStatus").asText(null));
            // 需求符合率明细：前端下钻时用"几分之几"，比一个总数更能解释"差在哪"
            JsonNode requirement = item.path("requirementChecks");
            if (requirement.isObject()) {
                Map<String, Object> checks = new LinkedHashMap<>();
                checks.put("total", requirement.path("total").asInt(0));
                checks.put("passed", requirement.path("passed").asInt(0));
                row.put("requirementChecks", checks);
            }
            rows.add(row);
        }
        return rows;
    }

    // ---------------------------------------------------------------- 内部

    /** 老数据兜底：failed 里去掉 observations 就是硬失败 */
    private static List<String> hardOnly(JsonNode item) {
        java.util.Set<String> observations = new LinkedHashSet<>(textList(item.path("observations")));
        List<String> hard = new ArrayList<>();
        for (String name : textList(item.path("failed"))) {
            if (!observations.contains(name)) {
                hard.add(name);
            }
        }
        return hard;
    }

    private List<AiEvalRun> recentRuns() {
        try {
            List<AiEvalRun> runs = runRepository.findTop200ByOrderByGeneratedAtDesc();
            return runs == null ? List.of() : runs;
        } catch (RuntimeException e) {
            log.warn("读取 ai_eval_runs 失败，回归看板暂不可用: {}", e.getMessage());
            return List.of();
        }
    }

    private Map<String, Object> point(AiEvalRun run) {
        JsonNode schema = schemaOf(run);
        if (schema == null || schema.isMissingNode()) {
            return null;
        }
        int total = schema.path("total").asInt(0);
        if (total <= 0) {
            return null;
        }
        Map<String, Object> point = new LinkedHashMap<>();
        point.put("runId", run.getRunId());
        point.put("generatedAt", run.getGeneratedAt() == null ? null : run.getGeneratedAt().toString());
        // usable 缺失（旧 run）保持 null，不要写成 0：0 会被画成"可用率暴跌"
        Integer usable = schema.hasNonNull("usable") ? schema.path("usable").asInt() : null;
        point.put("usable", usable);
        point.put("totalCases", total);
        // 分母优先用执行器算好的 usableBase（已剔除「已知问题豁免」的用例）。
        // 老 run 没有这个字段才退回归 total —— 而 total 含豁免用例，会让旧点的
        // 可用率偏低，趋势上出现一次"凭空变好"。这种断点是数据造成的，
        // 所以显式给出 usableBase 让前端能解释，而不是偷偷用 total 算出一个可比的假象。
        Integer usableBase = schema.hasNonNull("usableBase") ? schema.path("usableBase").asInt() : null;
        int divisor = usableBase == null ? total : usableBase;
        point.put("usableBase", usableBase);
        point.put("usableRate", usable == null || divisor == 0
                ? null : round((double) usable / divisor));
        point.put("schemaValid", schema.path("passed").asInt(0));
        point.put("metricVersion", schema.hasNonNull("metricVersion")
                ? schema.path("metricVersion").asInt() : 1);
        point.put("renderInconclusive",
                schema.hasNonNull("renderInconclusive") ? schema.path("renderInconclusive").asInt() : 0);
        point.put("observationGaps",
                schema.hasNonNull("observationGaps") ? schema.path("observationGaps").asInt() : null);
        // 需求符合率：null 表示这次没测需求类断言（老 run 或纯结构用例集），不是 0
        point.put("requirementRate",
                schema.hasNonNull("requirementRate") ? round(schema.path("requirementRate").asDouble()) : null);
        point.put("requirementTotal",
                schema.hasNonNull("requirementTotal") ? schema.path("requirementTotal").asInt() : null);
        return point;
    }

    /** 从已解析的 schema 段里取「可用的用例 id」；不再回查库 */
    private Set<String> usableCaseIds(JsonNode schema) {
        Set<String> ids = new LinkedHashSet<>();
        if (schema == null) {
            return ids;
        }
        for (JsonNode item : schema.path("cases")) {
            if (item.hasNonNull("usable") && item.path("usable").asBoolean()
                    && StringUtils.hasText(item.path("id").asText(null))) {
                ids.add(item.path("id").asText());
            }
        }
        return ids;
    }

    /** 从已解析的 schema 段里取「这次测过的用例 id」；退步判定要用它求交集 */
    private Set<String> measuredCaseIds(JsonNode schema) {
        Set<String> ids = new LinkedHashSet<>();
        if (schema == null) {
            return ids;
        }
        for (JsonNode item : schema.path("cases")) {
            String id = item.path("id").asText(null);
            if (StringUtils.hasText(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    private JsonNode schemaNode(String runId) {
        if (!StringUtils.hasText(runId)) {
            return null;
        }
        AiEvalRun stored;
        try {
            stored = runRepository.findByRunId(runId).orElse(null);
        } catch (RuntimeException e) {
            log.warn("读取 run 失败 runId={}: {}", runId, e.getMessage());
            return null;
        }
        if (stored == null) {
            return null;
        }
        return schemaOf(stored);
    }

    private JsonNode schemaOf(AiEvalRun run) {
        if (!StringUtils.hasText(run.getPayloadJson())) {
            return null;
        }
        JsonNode payload = EvalJson.tryRead(run.getPayloadJson());
        if (payload == null) {
            return null;
        }
        JsonNode schema = payload.path("schema");
        return schema.isObject() ? schema : null;
    }

    private static List<String> textList(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                if (StringUtils.hasText(item.asText(null))) {
                    values.add(item.asText());
                }
            }
        }
        return values;
    }

    private static double asDouble(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0;
    }

    private static double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }

    private static String orEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
