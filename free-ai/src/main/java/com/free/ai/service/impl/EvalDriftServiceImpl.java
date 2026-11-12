package com.free.ai.service.impl;
import com.free.ai.service.EvalDriftService;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.support.AiJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 读取 docs/eval/live 下的 live 基线，给漂移看板提供只读接口。
 * <p>
 * 目录结构由 live-gate 生成：
 * <pre>
 * live/2026-11-11-run3/
 *   drift-summary.json
 *   schema-results.json
 *   apply-summary.json
 *   gate-report.json
 *   drift/P2-G01.json
 * </pre>
 */
@Slf4j
@Service
public class EvalDriftServiceImpl implements EvalDriftService {

    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,120}$");

    private final AiJson aiJson;
    private final Path liveRoot;

    public EvalDriftServiceImpl(AiJson aiJson,
                            @Value("${ai.eval.live-root:../docs/eval/live}") String liveRoot) {
        this.aiJson = aiJson;
        this.liveRoot = Paths.get(liveRoot).toAbsolutePath().normalize();
    }

    public List<Map<String, Object>> runs(int limit) {
        List<Path> dirs = runDirectories();
        List<Map<String, Object>> result = new ArrayList<>();
        int max = Math.max(1, Math.min(limit, 100));
        for (Path dir : dirs) {
            if (result.size() >= max) {
                break;
            }
            Map<String, Object> run = readRun(dir, false);
            if (run != null) {
                result.add(run);
            }
        }
        return result;
    }

    public Map<String, Object> latest() {
        for (Path dir : runDirectories()) {
            Map<String, Object> run = readRun(dir, true);
            if (run != null) {
                return run;
            }
        }
        return null;
    }

    public Map<String, Object> run(String runId) {
        if (!safe(runId)) {
            return null;
        }
        Path dir = liveRoot.resolve(runId).normalize();
        if (!dir.startsWith(liveRoot) || !Files.isDirectory(dir)) {
            return null;
        }
        return readRun(dir, true);
    }

    public Map<String, Object> detail(String runId, String caseId) {
        if (!safe(runId) || !safe(caseId)) {
            return null;
        }
        Path file = liveRoot.resolve(runId).resolve("drift").resolve(caseId + ".json").normalize();
        if (!file.startsWith(liveRoot) || !Files.isRegularFile(file)) {
            return null;
        }
        JsonNode data = read(file);
        if (data == null || !data.isObject()) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("runId", runId);
        result.put("caseId", caseId);
        result.put("driftScore", data.path("driftScore").asDouble(0));
        result.put("stable", data.path("stable").asBoolean(false));
        result.put("breaking", toList(data.get("breaking")));
        result.put("warnings", toList(data.get("warnings")));
        result.put("info", toList(data.get("info")));
        return result;
    }

    public List<Map<String, Object>> trend(int limit) {
        List<Path> dirs = runDirectories();
        List<Map<String, Object>> result = new ArrayList<>();
        int max = Math.max(1, Math.min(limit, 100));
        for (Path dir : dirs) {
            if (result.size() >= max) {
                break;
            }
            Map<String, Object> run = readRun(dir, false);
            if (run == null) {
                continue;
            }
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("runId", run.get("runId"));
            point.put("generatedAt", run.get("generatedAt"));
            point.put("schemaRate", run.get("schemaRate"));
            point.put("applyRate", run.get("applyRate"));
            point.put("stable", run.get("stable"));
            point.put("breaking", run.get("breaking"));
            point.put("avgDriftScore", run.get("avgDriftScore"));
            result.add(point);
        }
        result.sort(Comparator.comparing(item -> String.valueOf(item.get("runId"))));
        return result;
    }

    private List<Path> runDirectories() {
        if (!Files.isDirectory(liveRoot)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(liveRoot)) {
            return stream.filter(Files::isDirectory)
                    .filter(dir -> Files.isRegularFile(dir.resolve("drift-summary.json")))
                    .sorted(Comparator.comparing((Path dir) -> dir.getFileName().toString()).reversed())
                    .toList();
        } catch (IOException e) {
            log.warn("读取 live 基线目录失败: root={}, error={}", liveRoot, e.getMessage());
            return List.of();
        }
    }

    private Map<String, Object> readRun(Path dir, boolean includeCases) {
        JsonNode drift = read(dir.resolve("drift-summary.json"));
        if (drift == null || !drift.isObject()) {
            return null;
        }
        JsonNode schema = read(dir.resolve("schema-results.json"));
        JsonNode apply = read(dir.resolve("apply-summary.json"));
        JsonNode gate = read(dir.resolve("gate-report.json"));
        int schemaTotal = schema == null ? drift.path("total").asInt(0) : schema.path("total").asInt(0);
        int schemaPassed = schema == null ? 0 : schema.path("passed").asInt(0);
        int applyTotal = apply == null ? 0 : apply.path("total").asInt(0);
        int applyPassed = apply == null ? 0 : apply.path("passed").asInt(0);
        JsonNode cases = drift.get("cases");
        double avgDrift = 0;
        int driftCases = 0;
        if (cases != null && cases.isArray()) {
            for (JsonNode item : cases) {
                if (item.hasNonNull("driftScore")) {
                    avgDrift += item.path("driftScore").asDouble();
                    driftCases++;
                }
            }
        }
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("runId", dir.getFileName().toString());
        run.put("generatedAt", drift.path("generatedAt").asText(null));
        run.put("schemaPassed", schemaPassed);
        run.put("schemaTotal", schemaTotal);
        run.put("schemaRate", schemaTotal == 0 ? 0 : round((double) schemaPassed / schemaTotal));
        run.put("applyPassed", applyPassed);
        run.put("applyTotal", applyTotal);
        run.put("applyRate", applyTotal == 0 ? 0 : round((double) applyPassed / applyTotal));
        run.put("gatePassed", gate != null && gate.path("passed").asBoolean(false));
        run.put("stable", drift.path("stable").asInt(0));
        run.put("breaking", drift.path("breaking").asInt(0));
        run.put("knownBreaking", drift.path("knownBreaking").asInt(0));
        run.put("warningCases", drift.path("warningCases").asInt(0));
        run.put("totalCases", drift.path("total").asInt(0));
        run.put("avgDriftScore", driftCases == 0 ? 0 : round(avgDrift / driftCases));
        if (includeCases && cases != null && cases.isArray()) {
            run.put("cases", toList(cases));
        }
        return run;
    }

    private JsonNode read(Path file) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return aiJson.tryRead(Files.readString(file));
        } catch (Exception e) {
            log.debug("读取 eval 文件失败: file={}, error={}", file, e.getMessage());
            return null;
        }
    }

    private List<JsonNode> toList(JsonNode node) {
        List<JsonNode> list = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(list::add);
        }
        return list;
    }

    private boolean safe(String value) {
        return StringUtils.hasText(value) && SAFE_ID.matcher(value).matches();
    }

    private double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }
}