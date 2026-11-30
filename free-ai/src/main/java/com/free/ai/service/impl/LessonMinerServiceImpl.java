package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.eval.EvalRemoteClient;
import com.free.ai.client.knowledge.ComponentContractProvider;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.repository.AiGenLessonRepository;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.service.LessonMinerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 规则挖取实现。
 * <p>
 * 设计上的三条硬约束（每一条都对应一次真实踩坑）：
 * <ol>
 *   <li><b>正文只能来自模板 + 平台真相</b>。{@code PROP_TYPE} 的期望类型从组件契约里读，
 *       不是猜的；契约查不到时宁可不生成规则（停 draft），也不写一句含糊的话 ——
 *       含糊的规则会被注入每一次生成，而看板看不出它错了。</li>
 *   <li><b>只有 mechanical 类会自动启用</b>。判据是"这句话对不对能不能被机器验证"：
 *       契约类能，需求类不能。不能验证的东西自动上线，等于把生产行为交给运气。</li>
 *   <li><b>幂等</b>。同一条规则重复挖到只刷新证据；人已经裁决过的（active/retired）
 *       绝不因为"又出现了"就被重置回 draft —— 那会让人刚做完的决定凭空失效。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LessonMinerServiceImpl implements LessonMinerService {

    /** 证据里最多留几条样例：给人判断用，不是给机器聚合用 */
    private static final int MAX_SAMPLES = 3;

    /** 单条正文的硬上限（字符）；与预算推算一致 */
    private static final int MAX_TEXT_CHARS = 120;

    private final AiGenLessonRepository lessonRepository;
    private final AiGenMetricRepository metricRepository;
    private final ComponentContractProvider contractProvider;
    private final EvalRemoteClient evalRemoteClient;
    private final AiProperties properties;

    @Override
    public Map<String, Object> mine(int days) {
        AiProperties.Lessons config = properties.getLessons();
        int window = days > 0 ? days : (config == null ? 7 : config.getMineDays());
        window = Math.max(1, Math.min(window, 30));

        Stats stats = new Stats();
        try {
            mineMetrics(window, stats);
        } catch (RuntimeException e) {
            log.warn("规则挖取（线上错误）失败: {}", e.getMessage());
        }
        try {
            mineEvalFailures(stats);
        } catch (RuntimeException e) {
            log.warn("规则挖取（评测失败）失败: {}", e.getMessage());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowDays", window);
        result.put("created", stats.created);
        result.put("refreshed", stats.refreshed);
        result.put("skipped", stats.skipped);
        result.put("candidates", stats.candidates);
        return result;
    }

    // ------------------------------------------------------------------ 来源一：线上错误签名

    /**
     * 近 N 天真实用户生成的问题签名 → 契约类规则。
     * <p>
     * 只读 {@code source=user}：评测流量的失败率与真实流量不同（评测跑的是固定题库，
     * 且环境没有业务后端），混进来会学出"评测环境专属"的规则。
     */
    private void mineMetrics(int days, Stats stats) {
        LocalDateTime since = LocalDateTime.now().minusDays(days);
        List<AiGenMetric> rows =
                metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(since);
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Map<String, Cluster> clusters = new LinkedHashMap<>();
        for (AiGenMetric row : rows) {
            if (!AiGenMetric.SOURCE_USER.equals(row.getSource())) {
                continue;
            }
            if (row.getIssueSignatures() == null || row.getIssueSignatures().isEmpty()) {
                continue;
            }
            LocalDate day = row.getCreatedAt() == null ? null : row.getCreatedAt().toLocalDate();
            for (String signature : row.getIssueSignatures()) {
                Signature parsed = Signature.parse(signature);
                if (parsed == null) {
                    continue;
                }
                Cluster cluster = clusters.computeIfAbsent(signature, ignored -> new Cluster(parsed));
                cluster.count++;
                if (day != null) {
                    cluster.days.add(day);
                }
                if (cluster.samples.size() < MAX_SAMPLES) {
                    cluster.samples.add(row.getScene() + "@"
                            + (row.getCreatedAt() == null ? "-" : row.getCreatedAt().toLocalDate()));
                }
            }
        }
        clusters.values().forEach(cluster -> upsertMechanical(cluster, stats));
    }

    private void upsertMechanical(Cluster cluster, Stats stats) {
        stats.candidates++;
        String expected = expectedTypeOf(cluster.signature);
        // 契约查不到期望值时**不生成规则**：没有平台真相，写出来的正文只能靠猜。
        // 这不是保守，是因为一条错的规则会跟随每一次生成，而看板上完全看不出来。
        boolean resolvable = AiGenLesson.KIND_UNKNOWN_PROP.equals(cluster.signature.code)
                ? expected != null || contractAvailable(cluster.signature.component)
                : expected != null;
        if (!resolvable) {
            stats.skipped++;
            return;
        }
        String text = renderText(cluster.signature, expected);
        if (text == null) {
            stats.skipped++;
            return;
        }
        AiGenLesson draft = new AiGenLesson();
        draft.setDedupKey("metric:" + cluster.signature.raw());
        draft.setKind(cluster.signature.code);
        draft.setTier(AiGenLesson.TIER_MECHANICAL);
        draft.setText(text);
        draft.setTargetCodes(List.of(cluster.signature.code));
        draft.setComponent(cluster.signature.component);
        draft.setPropPath(cluster.signature.propPath);
        draft.setWhenKeywords(List.of());
        draft.setAppliesTo(List.of("page_generate", "page_modify",
                "page_generate_from_plan", "page_repair"));
        draft.setEvidenceJson(evidence(cluster));
        draft.setEvidenceCount(cluster.count);
        draft.setEvidenceDays(cluster.days.size());
        draft.setStatus(AiGenLesson.STATUS_DRAFT);
        draft.setVerdict(AiGenLesson.VERDICT_PENDING);
        draft.setCreatedAt(LocalDateTime.now());
        draft.setVersion(1);

        // 自动启用：只有"契约可判定 + 证据够"才允许。阈值来自配置，方便线上先收紧再放宽。
        AiProperties.Lessons config = properties.getLessons();
        if (config != null && autoEligible(cluster, config)) {
            draft.setStatus(AiGenLesson.STATUS_ACTIVE);
            draft.setActivatedAt(LocalDateTime.now());
            draft.setDecidedBy("auto");
        }
        persist(draft, stats);
    }

    private boolean autoEligible(Cluster cluster, AiProperties.Lessons config) {
        return cluster.count >= Math.max(1, config.getAutoActivateMinCount())
                && cluster.days.size() >= Math.max(1, config.getAutoActivateMinDays());
    }

    /** 组件的契约是否可读（读不到就无法确认"这个属性确实不存在"） */
    private boolean contractAvailable(String component) {
        if (!StringUtils.hasText(component) || "?".equals(component)) {
            return false;
        }
        try {
            ComponentContractProvider.ComponentContract contract = contractProvider.get(component);
            return contract != null && contract.available() && contract.hasProps();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 从组件契约里取该属性的期望类型；取不到返回 null */
    private String expectedTypeOf(Signature signature) {
        if (!AiGenLesson.KIND_PROP_TYPE.equals(signature.code)) {
            return null;
        }
        if (!StringUtils.hasText(signature.component) || "?".equals(signature.component)) {
            return null;
        }
        if (!StringUtils.hasText(signature.propPath)) {
            return null;
        }
        try {
            ComponentContractProvider.ComponentContract contract =
                    contractProvider.get(signature.component);
            if (contract == null || !contract.available() || !contract.hasProps()) {
                return null;
            }
            JsonNode declared = findDeclared(contract.propsSchema(), signature.propPath);
            return declared == null ? null : renderType(declared);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 契约里查属性：先按完整路径（含 {@code formItem.name} 这种点号）查，
     * 再退回顶层键。与 {@code ComponentPropsChecker.findDeclared} 保持同一套优先级，
     * 否则"校验判它是对的、挖取却说查不到"这种自相矛盾会让人不知道该信谁。
     */
    private JsonNode findDeclared(JsonNode propsSchema, String propPath) {
        if (propsSchema == null || !propsSchema.isObject()) {
            return null;
        }
        String key = shortPropPath(propPath);
        JsonNode exact = propsSchema.get(key);
        if (exact != null) {
            return exact;
        }
        String top = key.contains(".") ? key.substring(0, key.indexOf('.')) : key;
        JsonNode topNode = propsSchema.get(top);
        if (topNode != null) {
            return topNode;
        }
        var names = propsSchema.fieldNames();
        while (names.hasNext()) {
            String declared = names.next();
            if (declared.startsWith(key + ".") || declared.startsWith(key + "[")) {
                return propsSchema.get(declared);
            }
        }
        return null;
    }

    private String renderType(JsonNode declared) {
        if (declared == null) {
            return null;
        }
        String type = declared.isTextual() ? declared.asText("") : declared.path("type").asText("");
        if (!StringUtils.hasText(type)) {
            return null;
        }
        return type.length() <= 40 ? type : type.substring(0, 40);
    }

    /**
     * 正文模板。只描述「平台要求什么」，不描述「模型上次写错什么」——
     * 后者会随模型版本变化而过期，前者是契约的一部分。
     */
    private String renderText(Signature signature, String expectedType) {
        String prop = shortPropPath(signature.propPath);
        String type = signature.component == null ? "组件" : signature.component;
        if (AiGenLesson.KIND_UNKNOWN_PROP.equals(signature.code)) {
            return clip(type + " 没有 " + prop + " 这个属性，不要写；"
                    + "需要同类效果请用组件契约里已声明的属性。");
        }
        if (!StringUtils.hasText(expectedType)) {
            return null;
        }
        return clip(type + " 的 " + prop + " 必须是 " + expectedType + "。");
    }

    /** {@code config.props.grids} → {@code grids}；{@code config.props.formItem.name} 保留两级 */
    static String shortPropPath(String propPath) {
        if (!StringUtils.hasText(propPath) || "-".equals(propPath)) {
            return "props";
        }
        String path = propPath;
        for (String prefix : new String[]{"config.props.", "props."}) {
            if (path.startsWith(prefix)) {
                path = path.substring(prefix.length());
                break;
            }
        }
        return path;
    }

    private String clip(String text) {
        if (text == null) {
            return null;
        }
        String single = text.replace('\n', ' ').replace('\r', ' ').trim();
        return single.length() <= MAX_TEXT_CHARS ? single : single.substring(0, MAX_TEXT_CHARS - 1) + "…";
    }

    private Map<String, Object> evidence(Cluster cluster) {
        List<LocalDate> ordered = new ArrayList<>(cluster.days);
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("count", cluster.count);
        evidence.put("days", cluster.days.size());
        evidence.put("firstSeen", ordered.isEmpty() ? null : ordered.get(0).toString());
        evidence.put("lastSeen", ordered.isEmpty()
                ? null : ordered.get(ordered.size() - 1).toString());
        evidence.put("samples", List.copyOf(cluster.samples));
        return evidence;
    }

    // ------------------------------------------------------------------ 来源二：评测失败断言

    /**
     * 最近一次评测的失败断言 → 需求类规则（一律 draft）。
     * <p>
     * 评测失败与线上失败的信息价值不同：线上告诉你"模型常犯什么"，
     * 评测告诉你"需求里有哪些约束没被满足"。后者往往连正确写法都需要人来定，
     * 所以不自动启用。
     */
    private void mineEvalFailures(Stats stats) {
        JsonNode latest = evalRemoteClient.regressionLatest();
        if (latest == null) {
            return;
        }
        String runId = latest.path("data").path("latest").path("runId").asText("");
        if (!StringUtils.hasText(runId)) {
            return;
        }
        JsonNode cases = evalRemoteClient.runCases(runId);
        if (cases == null || !cases.isArray()) {
            return;
        }
        Map<String, Cluster> clusters = new LinkedHashMap<>();
        for (JsonNode item : cases) {
            String caseId = item.path("id").asText("");
            JsonNode failed = item.has("failedHardChecks")
                    ? item.get("failedHardChecks") : item.get("failed");
            if (failed == null || !failed.isArray()) {
                continue;
            }
            for (JsonNode check : failed) {
                String name = check.asText("");
                if (!StringUtils.hasText(name)) {
                    continue;
                }
                Cluster cluster = clusters.computeIfAbsent(name,
                        ignored -> new Cluster(new Signature(kindOfCheck(name), null, name)));
                cluster.count++;
                if (cluster.samples.size() < MAX_SAMPLES && StringUtils.hasText(caseId)) {
                    cluster.samples.add(caseId + " · " + name);
                }
                if (!StringUtils.hasText(cluster.runId)) {
                    cluster.runId = runId;
                }
            }
        }
        clusters.forEach((checkName, cluster) -> upsertEvalLesson(checkName, cluster, stats));
    }

    private void upsertEvalLesson(String checkName, Cluster cluster, Stats stats) {
        stats.candidates++;
        AiGenLesson draft = new AiGenLesson();
        draft.setDedupKey("eval:" + checkName);
        draft.setKind(cluster.signature.code);
        draft.setTier(AiGenLesson.TIER_JUDGMENT);
        // 正文刻意留成"可读的事实 + 让人补充判断"的形式：机器只说"哪条断言没过"，
        // "该怎么满足"必须人来定 —— 让机器猜需求写法就是这一版最想避免的事。
        draft.setText(clip("评测断言「" + checkName + "」反复不通过（"
                + String.join("、", cluster.samples) + "），生成时必须满足该约束。"));
        draft.setTargetCodes(List.of());
        draft.setWhenKeywords(List.of());
        draft.setAppliesTo(List.of("page_generate", "page_modify",
                "page_generate_from_plan", "page_plan"));
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("count", cluster.count);
        evidence.put("runId", cluster.runId);
        evidence.put("check", checkName);
        evidence.put("samples", List.copyOf(cluster.samples));
        draft.setEvidenceJson(evidence);
        draft.setEvidenceCount(cluster.count);
        draft.setEvidenceDays(1);
        draft.setStatus(AiGenLesson.STATUS_DRAFT);
        draft.setVerdict(AiGenLesson.VERDICT_PENDING);
        draft.setCreatedAt(LocalDateTime.now());
        draft.setVersion(1);
        persist(draft, stats);
    }

    /** 断言名 → 规则类型（决定它投递到哪一层） */
    static String kindOfCheck(String checkName) {
        if (checkName == null) {
            return AiGenLesson.KIND_EVAL_CHECK;
        }
        if (checkName.startsWith("child:")) {
            return AiGenLesson.KIND_CHILD_TYPE;
        }
        if (checkName.startsWith("type:") || checkName.startsWith("anyType:")
                || checkName.startsWith("forbidden:") || checkName.startsWith("series:")
                || checkName.startsWith("forbiddenSeries:") || checkName.startsWith("style:")
                || checkName.startsWith("api:") || checkName.startsWith("field:")
                || checkName.startsWith("var:") || checkName.startsWith("ds:")
                || checkName.startsWith("dict:") || checkName.startsWith("min")
                || checkName.startsWith("max") || "forbidInventedApis".equals(checkName)) {
            return AiGenLesson.KIND_REQUIREMENT;
        }
        return AiGenLesson.KIND_EVAL_CHECK;
    }

    // ------------------------------------------------------------------ 落库

    /**
     * 幂等写入：已存在则只刷新证据与正文。
     * <p>
     * <b>绝不重置 status / dedupKey / decidedBy</b>：人已经裁决过的规则，
     * 不能因为"这周又出现了"就变回 draft —— 那等于人的决定有保质期。
     */
    private void persist(AiGenLesson draft, Stats stats) {
        AiGenLesson existing = lessonRepository.findByDedupKey(draft.getDedupKey()).orElse(null);
        if (existing == null) {
            lessonRepository.save(draft);
            stats.created++;
            return;
        }
        existing.setEvidenceJson(draft.getEvidenceJson());
        existing.setEvidenceCount(draft.getEvidenceCount());
        existing.setEvidenceDays(draft.getEvidenceDays());
        // 正文允许被刷新：模板变了（比如契约补充了期望类型）应该同步过去；
        // 但人工改过的正文不该被覆盖 —— decidedBy 非空且不是 auto，说明有人碰过。
        boolean humanEdited = StringUtils.hasText(existing.getDecidedBy())
                && !"auto".equals(existing.getDecidedBy());
        if (!humanEdited) {
            existing.setText(draft.getText());
        }
        lessonRepository.save(existing);
        stats.refreshed++;
    }

    // ------------------------------------------------------------------ 内部类型

    /** 一条问题签名的解析结果 */
    record Signature(String code, String component, String propPath) {

        static Signature parse(String raw) {
            if (!StringUtils.hasText(raw)) {
                return null;
            }
            String[] parts = raw.split("\\|", -1);
            if (parts.length < 3) {
                return null;
            }
            String code = parts[0].trim();
            if (!AiGenLesson.KIND_PROP_TYPE.equals(code) && !AiGenLesson.KIND_UNKNOWN_PROP.equals(code)) {
                return null;
            }
            return new Signature(code, parts[1].trim(), parts[2].trim());
        }

        String raw() {
            return code + "|" + component + "|" + propPath;
        }
    }

    /** 聚簇累加器 */
    private static final class Cluster {
        private final Signature signature;
        private int count;
        /** 去重的"出现过哪几天"：同一天错 100 次仍只算 1 天，否则单日突发就会被当成长期问题 */
        private final Set<LocalDate> days = new LinkedHashSet<>();
        private final List<String> samples = new ArrayList<>();
        private String runId;

        private Cluster(Signature signature) {
            this.signature = signature;
        }
    }

    private static final class Stats {
        private int created;
        private int refreshed;
        private int skipped;
        private int candidates;
    }

    /** 供其它服务复用：把签名集合去重成有序集合 */
    static Set<String> distinct(List<String> values) {
        return values == null ? Set.of() : new LinkedHashSet<>(values);
    }
}
