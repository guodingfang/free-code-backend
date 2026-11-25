package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.model.document.AiEvalRun;
import com.free.ai.model.dto.EvalRunPublishDTO;
import com.free.ai.repository.AiEvalRunRepository;
import com.free.ai.service.EvalAlertService;
import com.free.ai.service.EvalDriftService;
import com.free.ai.support.AiJson;
import com.free.ai.support.EvalCheckAttribution;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 评测漂移看板的数据来源。
 * <p>
 * 两个来源，读取时合并（同 runId Mongo 优先）：
 * <ol>
 *   <li>Mongo {@code ai_eval_runs}：{@code run-p2-generation-eval.mjs} 跑完把产物 POST 上来落库
 *       （{@code /api/ai/eval/drift/publish}）。jar / 容器部署不挂卷也有数据。</li>
 *   <li>磁盘 {@code ai.eval.live-root}：历史 run 与本地开发直接跑脚本的产物。</li>
 * </ol>
 * 磁盘目录布局由 live-gate 生成：
 * <pre>
 * live/2026-11-11-run3/
 *   drift-summary.json
 *   schema-results.json
 *   apply-summary.json
 *   gate-report.json
 *   drift/P2-G01.json
 * </pre>
 * 两条来源最终都走 {@link #buildRun} 产出同一形状的 Map，前端不需要区分。
 */
@Slf4j
@Service
public class EvalDriftServiceImpl implements EvalDriftService {

    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,120}$");

    /**
     * 评测的执行命令。`status.runCommand` 会原样返回它，前端不必再硬编码。
     * <p>
     * 之前前端把 `scripts/eval/run-p2-generation-eval.mjs` 写死在页面提示里，路径搬迁 + 脚本废弃后
     * 那句提示变成了"教人执行一条跑不通的命令"。命令只应该有一个来源。
     */
    private static final String RUN_COMMAND = "node scripts/eval/run-p2-generation-eval.mjs";

    private final AiJson aiJson;
    private final AiEvalRunRepository runRepository;

    /**
     * 告警服务用 {@link ObjectProvider} 延迟获取，而不是构造注入。
     * <p>
     * 原因：{@code EvalAlertServiceImpl} 依赖 {@code EvalDriftService}（要读 run 判健康），
     * 直接互相注入会形成构造器循环依赖、应用起不来。
     * 用 Provider 同时解决两件事：打破循环，以及"这个环境没装告警 Bean"时优雅跳过。
     */
    private final ObjectProvider<EvalAlertService> evalAlertServiceProvider;

    /**
     * 磁盘回落目录；{@code null} 表示已关闭（推荐状态）。
     * <p>
     * 评测结果与结构基线都已落 Mongo，磁盘目录只是历史保底。`docs/eval` 目录本身已删除，
     * 默认值若继续指向 `../docs/eval/live`，`status.root` 会返回一个**不存在的路径**，
     * 让人误以为"数据应该在那里"。
     */
    private final Path liveRoot;

    public EvalDriftServiceImpl(AiJson aiJson,
                                AiEvalRunRepository runRepository,
                                ObjectProvider<EvalAlertService> evalAlertServiceProvider,
                                @Value("${ai.eval.live-root:}") String liveRoot) {
        this.aiJson = aiJson;
        this.runRepository = runRepository;
        this.evalAlertServiceProvider = evalAlertServiceProvider;
        // 空字符串 = 关闭磁盘回落；只有显式配置目录时才启用
        this.liveRoot = StringUtils.hasText(liveRoot)
                ? Paths.get(liveRoot).toAbsolutePath().normalize() : null;
    }

    // ------------------------------------------------------------------ 读

    @Override
    public List<Map<String, Object>> runs(int limit) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (RunRef ref : mergedRefs()) {
            if (result.size() >= clamp(limit)) {
                break;
            }
            Map<String, Object> run = buildRun(ref, false);
            if (run != null) {
                result.add(run);
            }
        }
        return result;
    }

    @Override
    public Map<String, Object> latest() {
        for (RunRef ref : mergedRefs()) {
            Map<String, Object> run = buildRun(ref, true);
            if (run != null) {
                return run;
            }
        }
        return null;
    }

    @Override
    public Map<String, Object> run(String runId) {
        if (!safe(runId)) {
            return null;
        }
        RunRef ref = mergedRefs().stream()
                .filter(item -> item.runId().equals(runId))
                .findFirst()
                .orElse(null);
        return ref == null ? null : buildRun(ref, true);
    }

    @Override
    public Map<String, Object> detail(String runId, String caseId) {
        if (!safe(runId) || !safe(caseId)) {
            return null;
        }
        JsonNode caseNode = mongoCaseDetail(runId, caseId);
        if (caseNode == null) {
            caseNode = diskCaseDetail(runId, caseId);
        }
        if (caseNode == null || !caseNode.isObject()) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("runId", runId);
        result.put("caseId", caseId);
        result.put("driftScore", caseNode.path("driftScore").asDouble(0));
        result.put("stable", caseNode.path("stable").asBoolean(false));
        result.put("breaking", toList(caseNode.get("breaking")));
        result.put("warnings", toList(caseNode.get("warnings")));
        result.put("info", toList(caseNode.get("info")));
        return result;
    }

    @Override
    public List<Map<String, Object>> trend(int limit) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (RunRef ref : mergedRefs()) {
            if (result.size() >= clamp(limit)) {
                break;
            }
            Map<String, Object> run = buildRun(ref, false);
            if (run == null) {
                continue;
            }
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("runId", run.get("runId"));
            point.put("generatedAt", run.get("generatedAt"));
            point.put("schemaRate", run.get("schemaRate"));
            point.put("applyRate", run.get("applyRate"));
            // applyTotal / totalCases 必须给：只给比率前端无法区分
            // 「没跑应用烟测（0/0）」和「跑了但 0 通过（0/11）」—— 前者是无数据，后者是质量事故。
            point.put("applyPassed", run.get("applyPassed"));
            point.put("applyTotal", run.get("applyTotal"));
            point.put("schemaPassed", run.get("schemaPassed"));
            point.put("schemaTotal", run.get("schemaTotal"));
            point.put("totalCases", run.get("totalCases"));
            point.put("driftCases", run.get("driftCases"));
            point.put("stable", run.get("stable"));
            point.put("breaking", run.get("breaking"));
            point.put("avgDriftScore", run.get("avgDriftScore"));
            result.add(point);
        }
        // 趋势按时间正序画折线；generatedAt 缺失的排最前（历史脏数据）
        result.sort(Comparator
                .comparing((Map<String, Object> item) -> orEmpty(item.get("generatedAt")))
                .thenComparing(item -> String.valueOf(item.get("runId"))));
        return result;
    }

    // ------------------------------------------------------------------ 状态

    @Override
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        // 没有配置磁盘目录时不要回一个不存在的路径：前端会把它当成"数据应该在这里"
        result.put("root", liveRoot == null ? null : liveRoot.toString());
        boolean exists = liveRoot != null && Files.isDirectory(liveRoot);
        boolean readable = exists && Files.isReadable(liveRoot);
        int mongoCount = mongoRuns().size();
        int diskCount = runDirectories().size();
        List<RunRef> refs = mergedRefs();
        RunRef latestRef = refs.isEmpty() ? null : refs.get(0);

        result.put("exists", exists);
        result.put("readable", readable);
        result.put("source", source(mongoCount, diskCount));
        result.put("runCount", refs.size());
        result.put("mongoRunCount", mongoCount);
        result.put("diskRunCount", diskCount);
        // 缺 drift-summary.json 的目录不会出现在看板里（没配基线 / gate 没跑到漂移步骤）
        result.put("ignoredCount", Math.max(0, listDirectories().size() - diskCount));
        result.put("latestRunId", latestRef == null ? null : latestRef.runId());
        result.put("latestGeneratedAt", latestRef == null ? null : latestRef.generatedAt());
        // 命令的唯一来源：前端从这里取，不再硬编码路径
        result.put("runCommand", RUN_COMMAND);
        result.put("hint", hint(exists, readable, refs, latestRef));
        return result;
    }

    private String source(int mongoCount, int diskCount) {
        if (mongoCount > 0 && diskCount > 0) {
            return "mongo+files";
        }
        if (mongoCount > 0) {
            return "mongo";
        }
        return diskCount > 0 ? "files" : "none";
    }

    /**
     * 空态原因。
     * <p>
     * 注意这里**只说明"为什么没数据"**，执行命令统一走 {@code status.runCommand}。
     * 早期把命令写进 hint，结果脚本路径一变，提示就变成"教人执行一条不存在的命令"。
     */
    private String hint(boolean exists, boolean readable, List<RunRef> refs, RunRef latestRef) {
        if (!refs.isEmpty() && latestRef != null) {
            return null;
        }
        if (!refs.isEmpty()) {
            return "有 runId 但读不出内容：库里 payload 不完整，或目录里文件损坏";
        }
        if (liveRoot == null) {
            return "还没有任何 run：执行 " + RUN_COMMAND + "（跑完会自动 publish 到库）；"
                    + "也可手工 POST /api/ai/eval/drift/publish";
        }
        if (!exists && !readable) {
            return "还没有任何 run：执行 " + RUN_COMMAND + "（跑完会自动 publish 到库，"
                    + "不依赖挂载）；也可手工 POST /api/ai/eval/drift/publish";
        }
        if (!readable) {
            return "live 目录不可读：检查挂载权限与进程用户；或改用 publish 入库";
        }
        return "还没有任何 live 基线：执行 " + RUN_COMMAND + "（跑完会自动 publish 到库），"
                + "或手工 POST /api/ai/eval/drift/publish";
    }

    // ------------------------------------------------------------------ 写

    @Override
    public Map<String, Object> publish(EvalRunPublishDTO dto, Long userId, String username) {
        String runId = dto.getRunId() == null ? "" : dto.getRunId().trim();
        if (!SAFE_ID.matcher(runId).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "runId 只能是字母、数字、点、下划线、短横线，长度 1–120");
        }
        boolean hasAny = dto.getSchema() != null || dto.getApply() != null
                || dto.getGate() != null || dto.getDrift() != null
                || (dto.getCases() != null && !dto.getCases().isEmpty());
        if (!hasAny) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "至少要提供 schema / apply / gate / drift / cases 中的一段");
        }

        AiEvalRun run = runRepository.findByRunId(runId).orElseGet(AiEvalRun::new);
        run.setRunId(runId);
        run.setGeneratedAt(parseGeneratedAt(dto.getGeneratedAt()));
        run.setPublishedBy(StringUtils.hasText(username) ? username : String.valueOf(userId));
        run.setPublishedAt(LocalDateTime.now());
        run.setPayloadJson(aiJson.write(payload(dto)));
        AiEvalRun saved = runRepository.save(run);
        log.info("评测基线已发布: runId={}, by={}, schema={}/{}, apply={}/{}, breaking={}",
                runId, saved.getPublishedBy(),
                saved.getGeneratedAt(), dto.getSchema() == null ? "-" : dto.getSchema().path("passed").asText("-"),
                dto.getApply() == null ? "-" : dto.getApply().path("passed").asText("-"),
                dto.getDrift() == null ? "-" : dto.getDrift().path("breaking").asText("-"));
        Map<String, Object> built = buildFromMongo(runId, true);
        // 发布即告警：不接这一步，「评测失败/退化」只有主动打开看板的人才知道。
        // 放这里而不是放脚本，是因为 curl 手工 publish 也应当触发告警。
        notifyAlert(runId);
        if (built != null) {
            return built;
        }
        // 极端情况（payload 落库后解析失败）：至少把入库事实返回，避免前端以为没成功
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("runId", runId);
        fallback.put("generatedAt", saved.getGeneratedAt());
        fallback.put("source", "mongo");
        return fallback;
    }

    /**
     * 发布后触发告警。
     * <p>
     * 告警是旁路：未配置 webhook、重复告警去重、发送失败，都只记日志，
     * **绝不能让发布接口失败**——否则一次告警故障会连带把评测结果也弄丢。
     */
    private void notifyAlert(String runId) {
        try {
            EvalAlertService alertService = evalAlertServiceProvider.getIfAvailable();
            if (alertService == null) {
                return;
            }
            Map<String, Object> alert = alertService.notifyRun(runId);
            Object sent = alert.get("sent");
            if (Boolean.TRUE.equals(sent)) {
                log.warn("评测质量告警已发送 runId={}", runId);
            } else {
                log.info("评测质量告警未发送 runId={}, reason={}", runId, alert.get("reason"));
            }
        } catch (RuntimeException e) {
            log.warn("评测质量告警触发失败 runId={}: {}", runId, e.getMessage());
        }
    }

    private Map<String, Object> payload(EvalRunPublishDTO dto) {
        Map<String, Object> payload = new LinkedHashMap<>();
        putNode(payload, "schema", dto.getSchema());
        putNode(payload, "apply", dto.getApply());
        putNode(payload, "gate", dto.getGate());
        putNode(payload, "drift", dto.getDrift());
        if (dto.getCases() != null && !dto.getCases().isEmpty()) {
            payload.put("cases", dto.getCases());
        }
        // 四个版本号进 payload：历史结论可复现的前提
        putText(payload, "policyVersion", dto.getPolicyVersion());
        putText(payload, "capabilityRuleVersion", dto.getCapabilityRuleVersion());
        putText(payload, "caseSetVersion", dto.getCaseSetVersion());
        putText(payload, "evaluatorVersion", dto.getEvaluatorVersion());
        return payload;
    }

    private void putNode(Map<String, Object> target, String key, JsonNode value) {
        if (value != null && !value.isNull()) {
            target.put(key, value);
        }
    }

    private void putText(Map<String, Object> target, String key, String value) {
        if (StringUtils.hasText(value)) {
            target.put(key, value);
        }
    }

    private LocalDateTime parseGeneratedAt(String raw) {
        if (!StringUtils.hasText(raw)) {
            return LocalDateTime.now();
        }
        String value = raw.trim();
        try {
            return LocalDateTime.ofInstant(Instant.parse(value), ZoneId.systemDefault());
        } catch (DateTimeParseException ignored) {
            // 兼容不带 Z 的写法：2026-11-17T14:04:03
        }
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            log.warn("评测基线 generatedAt 无法解析，按发布时刻处理: {}", raw);
            return LocalDateTime.now();
        }
    }

    // ------------------------------------------------------------------ 来源索引

    /** 一个 run 的定位信息；来源不同，读取方式不同 */
    private record RunRef(String runId, String generatedAt, boolean mongo) {
    }

    private List<RunRef> mergedRefs() {
        Map<String, RunRef> byId = new LinkedHashMap<>();
        for (AiEvalRun run : mongoRuns()) {
            byId.put(run.getRunId(), new RunRef(run.getRunId(), iso(run.getGeneratedAt()), true));
        }
        for (Path dir : runDirectories()) {
            String runId = dir.getFileName().toString();
            byId.putIfAbsent(runId, new RunRef(runId, diskGeneratedAt(dir), false));
        }
        Comparator<RunRef> cmp = Comparator
                .comparing((RunRef ref) -> orEmpty(ref.generatedAt()))
                .thenComparing(RunRef::runId)
                .reversed();
        return byId.values().stream().sorted(cmp).toList();
    }

    private List<AiEvalRun> mongoRuns() {
        try {
            List<AiEvalRun> runs = runRepository.findTop200ByOrderByGeneratedAtDesc();
            return runs == null ? List.of() : runs;
        } catch (Exception e) {
            // Mongo 不可用不该让整个看板 500：退回磁盘来源
            log.warn("读取 ai_eval_runs 失败，降级为只读磁盘: {}", e.getMessage());
            return List.of();
        }
    }

    private List<Path> listDirectories() {
        if (liveRoot == null || !Files.isDirectory(liveRoot)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(liveRoot)) {
            return stream.filter(Files::isDirectory).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * 目录算不算一次 run：有漂移汇总、或有结构/应用结果之一就算。
     * 旧版 gate 没配基线时不产 drift-summary.json，只看它会把整次评测藏掉。
     */
    private List<Path> runDirectories() {
        if (liveRoot == null || !Files.isDirectory(liveRoot)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(liveRoot)) {
            return stream.filter(Files::isDirectory)
                    .filter(this::hasRunResult)
                    .sorted(Comparator.comparing((Path dir) -> dir.getFileName().toString()).reversed())
                    .toList();
        } catch (IOException e) {
            log.warn("读取 live 基线目录失败: root={}, error={}", liveRoot, e.getMessage());
            return List.of();
        }
    }

    private boolean hasRunResult(Path dir) {
        return Files.isRegularFile(dir.resolve("drift-summary.json"))
                || Files.isRegularFile(dir.resolve("schema-results.json"))
                || Files.isRegularFile(dir.resolve("apply-summary.json"));
    }

    /** 磁盘 run 的时间：漂移汇总优先，其次结构结果；都没有就返回 null（排最前） */
    private String diskGeneratedAt(Path dir) {
        JsonNode drift = read(dir.resolve("drift-summary.json"));
        if (drift != null && drift.isObject() && drift.hasNonNull("generatedAt")) {
            return drift.path("generatedAt").asText(null);
        }
        JsonNode schema = read(dir.resolve("schema-results.json"));
        if (schema != null && schema.isObject() && schema.hasNonNull("generatedAt")) {
            return schema.path("generatedAt").asText(null);
        }
        JsonNode apply = read(dir.resolve("apply-summary.json"));
        if (apply != null && apply.isObject() && apply.hasNonNull("generatedAt")) {
            return apply.path("generatedAt").asText(null);
        }
        return null;
    }

    // ------------------------------------------------------------------ 组装

    private Map<String, Object> buildRun(RunRef ref, boolean includeCases) {
        if (ref.mongo()) {
            return buildFromMongo(ref.runId(), includeCases);
        }
        // 磁盘来源的 ref 只会在启用磁盘回落时产生；这里仍防御一次，
        // 避免配置被改成空之后旧 ref 残留导致 NPE
        if (liveRoot == null) {
            return null;
        }
        return buildFromDisk(liveRoot.resolve(ref.runId()), includeCases);
    }

    private Map<String, Object> buildFromMongo(String runId, boolean includeCases) {
        AiEvalRun stored;
        try {
            stored = runRepository.findByRunId(runId).orElse(null);
        } catch (Exception e) {
            log.warn("读取 ai_eval_runs 单条失败: runId={}, error={}", runId, e.getMessage());
            return null;
        }
        if (stored == null || !StringUtils.hasText(stored.getPayloadJson())) {
            return null;
        }
        JsonNode payload = aiJson.tryRead(stored.getPayloadJson());
        if (payload == null || !payload.isObject()) {
            return null;
        }
        return buildRun(runId, "mongo", payload.get("schema"), payload.get("apply"),
                payload.get("gate"), payload.get("drift"), payload, includeCases);
    }

    private Map<String, Object> buildFromDisk(Path dir, boolean includeCases) {
        // 磁盘产物没有版本号（那是发布入库时才加的字段），meta 传 null
        return buildRun(dir.getFileName().toString(), "files",
                read(dir.resolve("schema-results.json")),
                read(dir.resolve("apply-summary.json")),
                read(dir.resolve("gate-report.json")),
                read(dir.resolve("drift-summary.json")), null, includeCases);
    }

    private Map<String, Object> buildRun(String runId,
                                         String source,
                                         JsonNode schema,
                                         JsonNode apply,
                                         JsonNode gate,
                                         JsonNode drift,
                                         JsonNode meta,
                                         boolean includeCases) {
        JsonNode driftData = drift != null && drift.isObject() ? drift : null;
        if (driftData == null && schema == null && apply == null) {
            // 三样都没有就没什么可展示的
            return null;
        }
        int schemaTotal = schema == null
                ? (driftData == null ? 0 : driftData.path("total").asInt(0))
                : schema.path("total").asInt(0);
        int schemaPassed = schema == null ? 0 : schema.path("passed").asInt(0);
        int applyTotal = apply == null ? 0 : apply.path("total").asInt(0);
        int applyPassed = apply == null ? 0 : apply.path("passed").asInt(0);
        JsonNode cases = driftData == null ? null : driftData.get("cases");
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
        run.put("runId", runId);
        run.put("generatedAt", driftData == null ? null : driftData.path("generatedAt").asText(null));
        run.put("source", source);
        // 没跑漂移（--drift=false 或首次运行没有基线）：看板要能说明「这一栏为什么是 0」
        run.put("driftMissing", driftData == null);
        run.put("schemaPassed", schemaPassed);
        run.put("schemaTotal", schemaTotal);
        run.put("schemaRate", schemaTotal == 0 ? 0 : round((double) schemaPassed / schemaTotal));
        run.put("applyPassed", applyPassed);
        run.put("applyTotal", applyTotal);
        // applyAvailable 显式给出"烟测到底跑没跑"：applyTotal=0 时 applyRate 仍是 0（保留旧语义），
        // 但前端必须靠这个布尔判断该显示「—」还是 0%，否则 0/0 会被读成"测了 11 条全失败"。
        run.put("applyAvailable", applyTotal > 0);
        run.put("applyRate", applyTotal == 0 ? 0 : round((double) applyPassed / applyTotal));
        run.put("gatePassed", gate != null && gate.path("passed").asBoolean(false));
        run.put("stable", driftData == null ? 0 : driftData.path("stable").asInt(0));
        run.put("breaking", driftData == null ? 0 : driftData.path("breaking").asInt(0));
        run.put("knownBreaking", driftData == null ? 0 : driftData.path("knownBreaking").asInt(0));
        run.put("warningCases", driftData == null ? 0 : driftData.path("warningCases").asInt(0));
        // 两个数字语义不同，必须分开给：
        //   totalCases = 本次运行覆盖的用例数（用户问"这次测了几条"看这个）
        //   driftCases = 实际参与漂移比对的条数（基线里没有对应结构的用例比不了）
        // 早期只有一个 totalCases 取 drift 的 total，基线不完整时会显示"共 1 个用例"，
        // 让人以为只跑了 1 条 —— 而实际跑了 11 条、只是漂移只比了 1 条。
        // driftCases 复用上面统计 avgDrift 时累加的那个（带 driftScore 的用例数），语义相同。
        run.put("totalCases", schemaTotal > 0 ? schemaTotal : driftCases);
        run.put("driftCases", driftCases);
        run.put("avgDriftScore", driftCases == 0 ? 0 : round(avgDrift / driftCases));
        // 口径版本透传：没有它们，历史结论无法解释（"当时为什么判通过"）。
        // 磁盘来源的老 run 没有这几项，给 null 而不是猜。
        run.put("policyVersion", textOrNull(meta, "policyVersion"));
        run.put("capabilityRuleVersion", textOrNull(meta, "capabilityRuleVersion"));
        run.put("caseSetVersion", textOrNull(meta, "caseSetVersion"));
        run.put("evaluatorVersion", textOrNull(meta, "evaluatorVersion"));
        // 多轮稳定性：以前只写进了 schema 段却没人读，等于采集了但看不见。
        // spread（极差）是最有信息量的一个数——它告诉人"单次结果能差多少"。
        run.put("stability", schema == null ? null : schema.get("stability"));
        run.put("rounds", schema == null ? null : schema.get("rounds"));
        // 评测侧归因：把"哪几条没过"翻译成"该往哪个方向改"。
        // 失败断言名本身就是语义编码（type: / ds: / child: / applySmoke …），不需要额外标注。
        run.put("attribution", EvalCheckAttribution.aggregate(schema == null ? null : schema.get("cases")));
        if (includeCases && cases != null && cases.isArray()) {
            run.put("cases", toList(cases));
        }
        return run;
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private JsonNode mongoCaseDetail(String runId, String caseId) {
        try {
            AiEvalRun stored = runRepository.findByRunId(runId).orElse(null);
            if (stored == null || !StringUtils.hasText(stored.getPayloadJson())) {
                return null;
            }
            JsonNode payload = aiJson.tryRead(stored.getPayloadJson());
            if (payload == null) {
                return null;
            }
            JsonNode cases = payload.path("cases");
            return cases.isObject() ? cases.get(caseId) : null;
        } catch (Exception e) {
            log.warn("读取用例明细失败: runId={}, caseId={}, error={}", runId, caseId, e.getMessage());
            return null;
        }
    }

    private JsonNode diskCaseDetail(String runId, String caseId) {
        if (liveRoot == null) {
            return null;
        }
        Path file = liveRoot.resolve(runId).resolve("drift").resolve(caseId + ".json").normalize();
        if (!file.startsWith(liveRoot) || !Files.isRegularFile(file)) {
            return null;
        }
        JsonNode data = read(file);
        return data == null || !data.isObject() ? null : data;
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

    private static String iso(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toInstant().toString();
    }

    private static String orEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private int clamp(int limit) {
        return Math.max(1, Math.min(limit, 100));
    }

    private boolean safe(String value) {
        return StringUtils.hasText(value) && SAFE_ID.matcher(value).matches();
    }

    private double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }
}
