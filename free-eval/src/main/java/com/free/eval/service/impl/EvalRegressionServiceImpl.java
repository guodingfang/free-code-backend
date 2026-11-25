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

    /** 当前判据口径版本；与脚本 publish 时写的 metricVersion 对齐 */
    private static final int CURRENT_METRIC_VERSION = 2;

    @Override
    public Map<String, Object> latest(int limit) {
        int size = Math.max(1, Math.min(limit, 50));
        List<AiEvalRun> runs = recentRuns();
        List<Map<String, Object>> points = new ArrayList<>();
        // 顺带把「本次可用的用例 id」按 runId 留下：上一版实现是按 runId 再回查一次库，
        // 等于把已经读到的 payload 扔掉重读 —— 多一次 IO 且容易出现「两次读到不同数据」。
        Map<String, Set<String>> usableByRun = new LinkedHashMap<>();
        for (AiEvalRun run : runs) {
            if (points.size() >= size) {
                break;
            }
            Map<String, Object> point = point(run);
            if (point != null) {
                points.add(point);
                usableByRun.put(run.getRunId(), usableCaseIds(schemaOf(run)));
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
        List<String> regressed = new ArrayList<>();
        List<String> fixed = new ArrayList<>();
        for (String id : previousUsable) {
            if (!latestUsable.contains(id)) {
                regressed.add(id);
            }
        }
        for (String id : latestUsable) {
            if (!previousUsable.contains(id)) {
                fixed.add(id);
            }
        }
        regressed.sort(String::compareTo);
        fixed.sort(String::compareTo);
        result.put("regressed", regressed);
        result.put("fixed", fixed);
        if (!regressed.isEmpty()) {
            result.put("note", "退步 " + regressed.size() + " 条："
                    + String.join("、", regressed) + "（上次可用，这次不可用）");
        }
        return result;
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
            row.put("renderStatus", item.path("renderStatus").asText(null));
            rows.add(row);
        }
        return rows;
    }

    // ---------------------------------------------------------------- 内部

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
        point.put("usableRate", usable == null || total == 0
                ? null : round((double) usable / total));
        point.put("schemaValid", schema.path("passed").asInt(0));
        point.put("metricVersion", schema.hasNonNull("metricVersion")
                ? schema.path("metricVersion").asInt() : 1);
        point.put("renderInconclusive",
                schema.hasNonNull("renderInconclusive") ? schema.path("renderInconclusive").asInt() : 0);
        point.put("observationGaps",
                schema.hasNonNull("observationGaps") ? schema.path("observationGaps").asInt() : null);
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
