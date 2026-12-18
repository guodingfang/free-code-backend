package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.eval.EvalRemoteClient;
import com.free.ai.client.knowledge.ComponentContractProvider;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiQualityCandidate;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.model.document.AiGenSample;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiGenSampleRepository;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.service.ItemMinerService;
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
 * 项挖掘实现。
 * <p>
 * 三条硬约束（每一条都对应一次真实踩坑）：
 * <ol>
 *   <li><b>正文只能来自模板 + 平台真相</b>。{@code PROP_TYPE} 的期望类型从组件契约里读，
 *       不是猜的；契约查不到时宁可不生成，也不写一句含糊的话 ——
 *       含糊的规则会被注入每一次生成，而看板看不出它错了。</li>
 *   <li><b>只有 mechanical 类会自动启用</b>。判据是"这句话对不对能不能被机器验证"：
 *       契约类能，需求类不能。不能验证的东西自动上线，等于把生产行为交给运气。</li>
 *   <li><b>幂等</b>。同一条重复挖到只刷新证据；人已经裁决过的绝不因为"又出现了"
 *       就被重置回 pending —— 那会让人刚做完的决定凭空失效。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ItemMinerServiceImpl implements ItemMinerService {

    /** 证据里最多留几条样例：给人判断用，不是给机器聚合用 */
    private static final int MAX_SAMPLES = 3;

    /** 从人改动推规则的门槛：一两次改动可能只是那个人这次的想法，凑够 3 次才算常见不满 */
    private static final int MIN_SAMPLE_SIGNALS = 3;

    private static final com.fasterxml.jackson.databind.ObjectMapper OBJECT_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /** 单条正文的硬上限（字符） */
    private static final int MAX_TEXT_CHARS = 120;

    /** 无线上码可度量时的说明（给人看，不是给模型看） */
    static final String UNMEASURABLE_NOTE =
            "该断言在线上没有对应错误码，单条效果无法度量；请用人工前后对比判断";

    /** 认不出的断言：仍然给一句模型能执行的话，而不是把断言名原样吐出去 */
    private static final String UNKNOWN_HINT =
            "严格按用户需求的组件范围与数据绑定生成，不要多也不要少。";

    /** 规则类项的场景白名单 */
    private static final List<String> RULE_TARGETS = List.of(
            "page_generate", "page_modify", "page_generate_from_plan", "page_repair");

    /** 需求类项还要投到 plan：组件组合在 plan 那一步就定死了 */
    private static final List<String> RULE_PLAN_TARGETS = List.of(
            "page_generate", "page_modify", "page_generate_from_plan", "page_plan");

    private final AiQualityItemRepository itemRepository;
    private final AiGenMetricRepository metricRepository;
    private final ComponentContractProvider contractProvider;
    private final EvalRemoteClient evalRemoteClient;
    private final AiGenSampleRepository sampleRepository;
    /** 只用来回答「待审候选题有几条」，与规则项是两条链路 */
    private final com.free.ai.repository.AiQualityCandidateRepository candidateRepository;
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
            log.warn("项挖掘（线上错误）失败: {}", e.getMessage());
        }
        try {
            mineEvalFailures(stats);
        } catch (RuntimeException e) {
            log.warn("项挖掘（评测失败）失败: {}", e.getMessage());
        }
        try {
            // 第三个来源：人改了什么。
            // 与上面两个的分工是**互补**而不是重叠：
            //   auto-metric 挖「机器为什么错」（校验器报出来的错）
            //   auto-sample 挖「人为什么不满意」（校验器不报、但人会手动改掉的东西）
            // 后者才是"模型过得去但不好用"的那部分。
            mineSamples(window, stats);
        } catch (RuntimeException e) {
            log.warn("项挖掘（协作样本）失败: {}", e.getMessage());
        }
        try {
            // 归正一次派生字段。为什么需要单独一趟：
            // 评测类项的证据只来自**最新一次** run，某一项如果这一轮没再出现，
            // 就永远不会被刷新 —— 于是它的 targetCodes 会一直停在旧版本（比如空），
            // 效果回写永远判 unmeasurable。dedupKey 里编码了来源与断言名，
            // 足够在没有任何新证据的情况下把派生字段重算一遍。
            refreshDerived();
        } catch (RuntimeException e) {
            log.warn("项派生字段归正失败: {}", e.getMessage());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowDays", window);
        // ⚠️ 这里产出的**只有「规则项」**（ai_quality_items），不产出候选题。
        // 候选题来自 `ai_quality_candidates`（由协作样本派生，人确认后进题库），
        // 是另一条链路 —— 但两者在中文里都曾叫「候选」，导致过真实的误解：
        // 前端提示「候选在自成长 → 待处理里等人确认」，而待处理其实是规则项，
        // 用户点了汇入看到「刷新 1」就跑去待处理，发现是 0，以为数据不一致。
        // 所以：字段名显式带 rules，并把两个数字分开给。
        result.put("scope", "rules");
        result.put("created", stats.created);
        result.put("refreshed", stats.refreshed);
        result.put("skipped", stats.skipped);
        // 原 `candidates` 改名：它的真身是「本次触及的聚类数」（含证据不足没成项的）。
        // 叫 candidates 会让人以为"生成了 N 条候选"。
        result.put("clusters", stats.candidates);
        // 挖掘后「待处理规则项」的真实条数：直接回答"待处理里现在有没有东西"，
        // 前端不必自己再去查一次，也不会把 refreshed 误读成待处理。
        result.put("pendingAfter", pendingCount());
        // 待审候选题条数（另一条链路）：有值也不代表规则项进了待处理
        result.put("candidatesAfter", candidateRepository.countByStatus(
                AiQualityCandidate.STATUS_CANDIDATE));
        return result;
    }

    private long pendingCount() {
        try {
            return itemRepository.countByStatus(AiQualityItem.STATUS_PENDING);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ 来源一：线上错误签名

    /**
     * 近 N 天的问题签名 → 契约类项。
     * <p>
     * <b>为什么这里能吃评测流量</b>：契约类错误（{@code PROP_TYPE} / {@code UNKNOWN_PROP}）
     * 由组件契约决定，与数据后端、环境都没有关系 —— 评测跑的是同一份 prompt、同一份契约，
     * 所以它产生的这类错误是**真实的模型行为**，不是"评测环境专属"。
     * 而资源类失败（接口取不到数据）才是环境相关的，那类签名根本不会走到这里
     * （{@link Signature#parse} 只认这两个码）。
     * <p>
     * 早期实现一律只读 {@code source=user}，结果是：评测一口气跑 11 条题产生的
     * 真实契约错误全部被丢掉，而真实用户量又不够，证据永远攒不到 ——
     * 系统看起来"在学"，其实什么都没学到。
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
                    String source = AiGenMetric.SOURCE_EVAL.equals(row.getSource()) ? "eval" : "user";
                    cluster.samples.add(source + "@" + row.getScene() + "@"
                            + (row.getCreatedAt() == null ? "-" : row.getCreatedAt().toLocalDate()));
                }
            }
        }
        clusters.values().forEach(cluster -> upsertMechanical(cluster, stats));
    }

    private void upsertMechanical(Cluster cluster, Stats stats) {
        stats.candidates++;
        String expected = expectedTypeOf(cluster.signature);
        // 契约查不到期望值时**不生成**：没有平台真相，写出来的正文只能靠猜。
        // 这不是保守，是因为一条错的项会跟随每一次生成，而看板上完全看不出来。
        boolean resolvable = AiQualityItem.KIND_UNKNOWN_PROP.equals(cluster.signature.code)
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
        AiQualityItem draft = new AiQualityItem();
        draft.setDedupKey("item:metric:" + cluster.signature.raw());
        draft.setType(AiQualityItem.TYPE_RULE);
        draft.setKind(cluster.signature.code);
        draft.setSource(AiQualityItem.SOURCE_AUTO_METRIC);
        draft.setText(text);
        draft.setTitle(text.length() > 40 ? text.substring(0, 40) : text);
        draft.setTargetCodes(List.of(cluster.signature.code));
        draft.setComponent(cluster.signature.component);
        draft.setPropPath(cluster.signature.propPath);
        draft.setWhenKeywords(List.of());
        draft.setAppliesTo(RULE_TARGETS);
        draft.setLayers(List.of(AiQualityItem.LAYER_ACT));
        draft.setEvidence(evidence(cluster));
        draft.setEvidenceCount(cluster.count);
        draft.setEvidenceDays(cluster.days.size());
        draft.setStatus(AiQualityItem.STATUS_PENDING);
        draft.setVerdict(AiQualityItem.VERDICT_PENDING);
        draft.setCreatedAt(LocalDateTime.now());
        draft.setVersion(1);

        // 自动启用：只有"契约可判定 + 证据够"才允许。阈值来自配置，方便线上先收紧再放宽。
        AiProperties.Lessons config = properties.getLessons();
        if (config != null && autoEligible(cluster, config)) {
            draft.setStatus(AiQualityItem.STATUS_ACTIVE);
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
        if (!AiQualityItem.KIND_PROP_TYPE.equals(signature.code)) {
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
     * 否则"校验判它是对的、挖掘却说查不到"这种自相矛盾会让人不知道该信谁。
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
        if (AiQualityItem.KIND_UNKNOWN_PROP.equals(signature.code)) {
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

    // ------------------------------------------------------------------ 来源三：人改了什么
    //
    // 与上面两个来源的分工是**互补**而不是重叠：
    //   auto-metric 挖「机器为什么错」—— 校验器报出来的错；
    //   auto-sample 挖「人为什么不满意」—— 校验器不报、但人会手动改掉的东西。
    // 后者才是"模型过得去但不好用"的那部分，也是这块最有价值的新增能力。

    /** 一个"人改了 X"的聚类 */
    private static final class SampleCluster {
        private final String key;
        private final String type;
        private final boolean removed;
        private final Set<String> scenes = new LinkedHashSet<>();
        private final List<String> samples = new ArrayList<>();
        private int count;

        private SampleCluster(String key, String type, boolean removed) {
            this.key = key;
            this.type = type;
            this.removed = removed;
        }
    }

    /**
     * 协作样本的 diff → 规则（一律 pending，不自动启用）。
     * <p>
     * <b>为什么一律 pending</b>：从"人改了 X"推出来的规范，本质上是**某个人的偏好**。
     * 他删了 Button 可能只是这个页面不需要，不代表所有页都不该有。
     * 所以必须人看一眼再决定要不要变成通用规则。
     * <p>
     * <b>正文必须写成"平台要求"，不能写"人删了 X"</b>：后者是证据（人看的），
     * 前者才是模型能执行的约束。两者分开放 —— 前者进 {@code text}，后者进 {@code evidence}。
     */
    private void mineSamples(int days, Stats stats) {
        LocalDateTime since = LocalDateTime.now().minusDays(days);
        List<AiGenSample> samples = sampleRepository
                .findTop1000ByCreatedAtAfterOrderByCreatedAtDesc(since);
        if (samples == null || samples.isEmpty()) {
            return;
        }
        Map<String, SampleCluster> clusters = new LinkedHashMap<>();
        for (AiGenSample sample : samples) {
            // 评测样本不进：它跑的是固定题库，产生的 diff 只能反映那 11 条题
            if (AiGenSample.SOURCE_EVAL.equals(sample.getSource())) {
                continue;
            }
            Map<String, Object> diff = readMap(sample.getDiffJson());
            if (diff == null || diff.isEmpty()) {
                continue;
            }
            collectTypes(diff, "typesRemoved", true, sample, clusters);
            collectTypes(diff, "typesAdded", false, sample, clusters);
        }
        clusters.values().forEach(cluster -> upsertSampleRule(cluster, stats));
    }

    @SuppressWarnings("unchecked")
    private void collectTypes(Map<String, Object> diff, String field, boolean removed,
                              AiGenSample sample, Map<String, SampleCluster> clusters) {
        Object raw = diff.get(field);
        if (!(raw instanceof List<?> list)) {
            return;
        }
        for (Object item : list) {
            if (item == null) {
                continue;
            }
            String type = String.valueOf(item);
            if (type.isBlank()) {
                continue;
            }
            String key = (removed ? "removed:" : "added:") + type;
            SampleCluster cluster = clusters.computeIfAbsent(key,
                    ignored -> new SampleCluster(key, type, removed));
            cluster.count++;
            if (StringUtils.hasText(sample.getScene())) {
                cluster.scenes.add(sample.getScene());
            }
            if (cluster.samples.size() < MAX_SAMPLES && StringUtils.hasText(sample.getId())) {
                cluster.samples.add(sample.getId());
            }
        }
    }

    /** 一个聚类 → 一条规则项 */
    private void upsertSampleRule(SampleCluster cluster, Stats stats) {
        // 门槛 3：一两次改动可能只是那个人这次的想法，凑够 3 次才算"常见不满"
        if (cluster.count < MIN_SAMPLE_SIGNALS) {
            return;
        }
        stats.candidates++;
        String scene = cluster.scenes.isEmpty() ? "页面生成" : sceneLabel(cluster.scenes);
        // 正文写"平台要求"，不写"人删了 X"：后者模型读不懂
        String text = cluster.removed
                ? clip(scene + "里不要出现 " + cluster.type + " 组件。")
                : clip(scene + "需要包含 " + cluster.type + " 组件。");
        if (text == null) {
            stats.skipped++;
            return;
        }

        AiQualityItem draft = new AiQualityItem();
        draft.setDedupKey("item:sample:" + cluster.key);
        draft.setType(AiQualityItem.TYPE_RULE);
        // 契约类 kind → 进「已知缺陷」段（讲"别碰这个坑"）；
        // 需求类 → 进「额外要求」段（讲"要多做这个"）
        draft.setKind(cluster.removed ? AiQualityItem.KIND_REQUIREMENT
                : AiQualityItem.KIND_REQUIREMENT);
        draft.setSource(AiQualityItem.SOURCE_AUTO_SAMPLE);
        draft.setText(text);
        draft.setTitle(text.length() > 40 ? text.substring(0, 40) : text);
        draft.setTargetCodes(List.of());
        draft.setWhenKeywords(List.of());
        draft.setAppliesTo(List.of("page_generate", "page_modify",
                "page_generate_from_plan", "page_repair"));
        draft.setLayers(List.of(AiQualityItem.LAYER_ACT));

        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("count", cluster.count);
        evidence.put("scenes", List.copyOf(cluster.scenes));
        evidence.put("samples", List.copyOf(cluster.samples));
        // 证据里保留"人做了什么"的原话 —— 那是人看的，不是给模型看的
        evidence.put("observed", cluster.removed
                ? cluster.count + " 个样本里人删掉了 " + cluster.type
                : cluster.count + " 个样本里人补上了 " + cluster.type);
        draft.setEvidence(evidence);
        draft.setEvidenceCount(cluster.count);
        draft.setEvidenceDays(1);
        // 不自动启用：从个人偏好推出来的规范必须人确认。
        // 而且没有线上错误码 —— 效果只能靠人工对比，如实标成 unmeasurable
        draft.setStatus(AiQualityItem.STATUS_PENDING);
        draft.setVerdict(AiQualityItem.VERDICT_PENDING);
        draft.setEffectNote("来自人改动的观察，该维度没有可度量的线上错误码；"
                + "效果需人工前后对比");
        draft.setCreatedAt(LocalDateTime.now());
        draft.setVersion(1);
        persist(draft, stats);
    }

    private static String sceneLabel(Set<String> scenes) {
        if (scenes.size() > 1) {
            return "页面生成";
        }
        String scene = scenes.iterator().next();
        return switch (scene) {
            case "page_generate" -> "整页生成";
            case "page_modify" -> "页面修改";
            case "page_generate_from_plan" -> "按规划生成";
            default -> "页面生成";
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readMap(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return OBJECT_MAPPER.readValue(json, Map.class);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 来源二：评测失败断言

    /**
     * 最近一次评测的失败断言 → 需求类项（一律 pending）。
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
        clusters.forEach(this::upsertEvalItem);
    }

    private void upsertEvalItem(String checkName, Cluster cluster) {
        AiQualityItem draft = new AiQualityItem();
        draft.setDedupKey("item:eval:" + checkName);
        draft.setType(AiQualityItem.TYPE_RULE);
        draft.setKind(cluster.signature.code);
        draft.setSource(AiQualityItem.SOURCE_AUTO_EVAL);
        // 正文必须写成「模型该怎么做」，不能写成「哪条题没通过」。
        // 第一版直接拼了用例 id（"评测断言「hasDataSource」反复不通过（P2-G03 · …）"），
        // 那样注入给模型是一句它无法执行的话 —— 模型不知道 P2-G03 是什么，
        // 也不知道"满足该约束"具体要写什么。用例 id 留在 evidence 里，那是给人看的。
        String text = clip(evalHint(checkName));
        draft.setText(text);
        draft.setTitle(text == null ? checkName
                : (text.length() > 40 ? text.substring(0, 40) : text));
        // 目标码：只有能映射到**线上校验码**的断言才设。
        // 不设的后果很具体：效果回写会判 unmeasurable（而不是 pending），
        // 人一眼就知道"这条只能靠人工对比"。
        List<String> targets = targetCodesOf(checkName);
        draft.setTargetCodes(targets);
        draft.setEffectNote(targets.isEmpty() ? UNMEASURABLE_NOTE : null);
        draft.setWhenKeywords(List.of());
        draft.setAppliesTo(appliesToForEval(checkName));
        draft.setLayers(layersForEval(checkName));
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("count", cluster.count);
        evidence.put("runId", cluster.runId);
        evidence.put("check", checkName);
        evidence.put("samples", List.copyOf(cluster.samples));
        draft.setEvidence(evidence);
        draft.setEvidenceCount(cluster.count);
        draft.setEvidenceDays(1);
        draft.setStatus(AiQualityItem.STATUS_PENDING);
        draft.setVerdict(AiQualityItem.VERDICT_PENDING);
        draft.setCreatedAt(LocalDateTime.now());
        draft.setVersion(1);
        persist(draft, new Stats());
    }

    /**
     * 断言名 → 给模型看的一句话约束。
     * <p>
     * 覆盖常见断言；认不出的名字退回一句**仍然可执行**的通用话，而不是把断言名原样塞进去。
     */
    static String evalHint(String checkName) {
        if (checkName == null) {
            return UNKNOWN_HINT;
        }
        // 评测的硬检查码（sse / parseOk / …）原本没有模板，全部落到 UNKNOWN_HINT，
        // 于是「校验失败」和「解析失败」在台账里是同一句话，看起来像 4 条重复项。
        // 实际上它们各自是独立的检查码，这里给每个码一句可执行、互不相同的约束。
        if (checkName.equals("sse")) {
            return "一次生成必须完整输出页面结果：不要返回空内容，也不要在中途结束。";
        }
        if (checkName.equals("parseOk")) {
            return "必须返回一个包含 PageSchema 的合法 JSON 对象"
                    + "（{schema:…} 或直接 elementsMap/elements），不要夹带非 JSON 文本。";
        }
        if (checkName.equals("truncated")) {
            return "页面 JSON 要一次写完并正确闭合：不要重复或省略大段内容，篇幅过长会被截断。";
        }
        if (checkName.equals("schema")) {
            return "页面结果必须包含 elementsMap 与 root，且 root 指向根元素，不能返回空结构。";
        }
        if (checkName.equals("validated")) {
            return "页面结构必须通过平台结构校验：元素类型、props 属性名与父子层级都按"
                    + " page-schema-guide 写。";
        }
        if (checkName.equals("errors")) {
            return "结构校验不能有错误：不要使用组件不存在的属性，也不要把子元素放错父级或直接放在顶层。";
        }
        if (checkName.equals("applySmoke")) {
            return "页面要能直接应用并正常渲染：不要引用不存在的组件、属性或接口。";
        }
        if (checkName.equals("hasDataSource") || checkName.equals("dataBinding")) {
            return "图表、表格、指标卡这类数据组件必须绑定数据来源"
                    + "（config.api.apiId / dataSourceCode / dictType），"
                    + "否则用户打开是空壳页面。";
        }
        if (checkName.equals("forbidInventedApis")) {
            return "只能引用 platformResources / referencePages 里真实存在的接口与字段，"
                    + "不要编造接口地址。";
        }
        if (checkName.startsWith("type:")) {
            return "页面必须包含 " + checkName.substring("type:".length()) + " 组件。";
        }
        if (checkName.startsWith("anyType:")) {
            return "页面必须包含以下组件之一：" + checkName.substring("anyType:".length())
                    .replace("|", " / ") + "。";
        }
        if (checkName.startsWith("forbidden:")) {
            return "页面里不要出现 " + checkName.substring("forbidden:".length()) + " 组件。";
        }
        if (checkName.startsWith("child:")) {
            String body = checkName.substring("child:".length());
            return "子元素必须放进正确的父级（" + body.replace(">", " > ")
                    + "），不要把子元素摊平到顶层。";
        }
        if (checkName.startsWith("series:")) {
            return "图表的 series 必须包含 " + checkName.substring("series:".length()) + "。";
        }
        if (checkName.startsWith("forbiddenSeries:")) {
            return "图表的 series 不要用 " + checkName.substring("forbiddenSeries:".length()) + "。";
        }
        if (checkName.startsWith("api:")) {
            return "页面要引用真实接口 " + checkName.substring("api:".length())
                    + "（从平台资源目录取，不要自己拼）。";
        }
        if (checkName.startsWith("field:")) {
            return "绑定的字段名要从接口契约/参考页面里复制（如 "
                    + checkName.substring("field:".length())
                    + "），不要自造字段名。";
        }
        if (checkName.startsWith("var:")) {
            return "页面变量要包含 " + checkName.substring("var:".length())
                    + "，并在 API 的 variableWrites 里写回。";
        }
        if (checkName.startsWith("ds:")) {
            return "数据源只能引用已发布的 " + checkName.substring("ds:".length()) + "。";
        }
        if (checkName.startsWith("dict:")) {
            return "字典只能引用已存在的 " + checkName.substring("dict:".length()) + "。";
        }
        if (checkName.startsWith("style:")) {
            return "组件样式里要给出 " + checkName.substring("style:".length()) + "。";
        }
        if ("minTableColumns".equals(checkName)) {
            return "表格至少要有题目要求的列数，列要能承载明细字段，不要只用一列。";
        }
        if ("maxChartGrids".equals(checkName)) {
            return "一个页面只保留一个图表网格；多个图表用 Tabs 切换承载。";
        }
        if (checkName.startsWith("metrics")) {
            return "指标与接口必须来自平台资源目录，不要自造 code。";
        }
        return UNKNOWN_HINT;
    }

    /**
     * 断言名 → 线上校验码。
     * <p>
     * 只映射**确实存在**的线上码（{@code PageSchemaValidator} / {@code ComponentPropsChecker}
     * 真实产出的那几个）。映射不到就返回空列表 —— 造一个不存在的码会让效果回写
     * 永远算不出命中，看起来像"这条无效"，而真相是"它根本没被度量"。
     */
    static List<String> targetCodesOf(String checkName) {
        if (checkName == null) {
            return List.of();
        }
        if ("hasDataSource".equals(checkName) || "dataBinding".equals(checkName)) {
            return List.of("NO_DATA_BINDING");
        }
        if (checkName.startsWith("child:")) {
            return List.of("CHILD_TYPE");
        }
        if (checkName.startsWith("dict:")) {
            return List.of("UNKNOWN_DICT");
        }
        // type: / field: / api: / var: / series: / style: / min* / max* / forbidInventedApis
        // 都属于"需求做没做对"，线上校验器不产出这类码 —— 它们只能靠人工对比衡量。
        return List.of();
    }

    /** 场景白名单：需求/组件类要同时覆盖 page_plan（组件组合在 plan 定死） */
    static List<String> appliesToForEval(String checkName) {
        String kind = kindOfCheck(checkName);
        if (AiQualityItem.KIND_REQUIREMENT.equals(kind)
                || AiQualityItem.KIND_CHILD_TYPE.equals(kind)) {
            return RULE_PLAN_TARGETS;
        }
        return RULE_TARGETS;
    }

    /**
     * 投递层。
     * <p>
     * 只有 {@code ACTION} 类才进 reason（那是"选哪个动作"的约束）；
     * 需求/组件类进 plan + act；契约属性类只进 act（规划不写 props，注入了纯属浪费预算）。
     */
    static List<String> layersForEval(String checkName) {
        String kind = kindOfCheck(checkName);
        if (AiQualityItem.KIND_ACTION.equals(kind)) {
            return List.of(AiQualityItem.LAYER_REASON);
        }
        if (AiQualityItem.KIND_REQUIREMENT.equals(kind)
                || AiQualityItem.KIND_CHILD_TYPE.equals(kind)
                || AiQualityItem.KIND_DATA_BINDING.equals(kind)) {
            return List.of(AiQualityItem.LAYER_PLAN, AiQualityItem.LAYER_ACT);
        }
        return List.of(AiQualityItem.LAYER_ACT);
    }

    /** 断言名 → 分类（决定投递层与效果度量口径） */
    static String kindOfCheck(String checkName) {
        if (checkName == null) {
            return AiQualityItem.KIND_EVAL_CHECK;
        }
        if (checkName.startsWith("child:")) {
            return AiQualityItem.KIND_CHILD_TYPE;
        }
        // 字典引用错误与契约类同源：UNKNOWN_DICT 是线上校验器真实产出的码，
        // 与"需求没被满足"不同 —— 它只需要在 act 层修，不需要改规划。
        if (checkName.startsWith("dict:")) {
            return AiQualityItem.KIND_UNKNOWN_DICT;
        }
        // 绑定缺失是"有数据组件却没接来源"，与结构类错误不同：
        // 它单列一个分类，才能让效果回写按 NO_DATA_BINDING 这个码去度量。
        if ("hasDataSource".equals(checkName) || "dataBinding".equals(checkName)) {
            return AiQualityItem.KIND_DATA_BINDING;
        }
        if (checkName.startsWith("type:") || checkName.startsWith("anyType:")
                || checkName.startsWith("forbidden:") || checkName.startsWith("series:")
                || checkName.startsWith("forbiddenSeries:") || checkName.startsWith("style:")
                || checkName.startsWith("api:") || checkName.startsWith("field:")
                || checkName.startsWith("var:") || checkName.startsWith("ds:")
                || checkName.startsWith("min") || checkName.startsWith("max")
                || "forbidInventedApis".equals(checkName)) {
            return AiQualityItem.KIND_REQUIREMENT;
        }
        return AiQualityItem.KIND_EVAL_CHECK;
    }

    // ------------------------------------------------------------------ 落库

    /**
     * 幂等写入：已存在则只刷新证据与派生字段。
     * <p>
     * <b>绝不重置 status / dedupKey / decidedBy</b>：人已经裁决过的项，
     * 不能因为"这周又出现了"就变回 pending —— 那等于人的决定有保质期。
     */
    private void persist(AiQualityItem draft, Stats stats) {
        AiQualityItem existing = itemRepository.findByDedupKey(draft.getDedupKey()).orElse(null);
        if (existing == null) {
            itemRepository.save(draft);
            stats.created++;
            return;
        }
        existing.setEvidence(draft.getEvidence());
        existing.setEvidenceCount(draft.getEvidenceCount());
        existing.setEvidenceDays(draft.getEvidenceDays());
        // 分类与投递目标跟着模板走：模板升级会把 hasDataSource 从 EVAL_CHECK 细化成
        // DATA_BINDING，投递层也随之变化。这些是**机器判断**，不是人的决定，所以随模板刷新。
        // targetCodes / effectNote 同理：早期版本给评测类一律留空，
        // 于是它们永远判 unmeasurable；刷新一次就能让老项重新变得可度量。
        existing.setKind(draft.getKind());
        existing.setAppliesTo(draft.getAppliesTo());
        existing.setLayers(draft.getLayers());
        existing.setTargetCodes(draft.getTargetCodes());
        existing.setEffectNote(draft.getEffectNote());
        // 正文允许被刷新：模板变了（比如契约补充了期望类型）应该同步过去；
        // 但人工改过的正文不该被覆盖 —— decidedBy 非空且不是 auto，说明有人碰过。
        boolean humanEdited = StringUtils.hasText(existing.getDecidedBy())
                && !"auto".equals(existing.getDecidedBy());
        if (!humanEdited) {
            existing.setText(draft.getText());
            existing.setTitle(draft.getTitle());
        }
        itemRepository.save(existing);
        stats.refreshed++;
    }

    // ------------------------------------------------------------------ 派生字段归正

    /**
     * 按 dedupKey 重算 kind / layers / appliesTo / targetCodes / effectNote。
     * <p>
     * 只改**机器派生**字段，不碰 status / text / 人工裁决。
     * 这样模板升级对存量项立即生效，不需要等它们各自的证据源重新出现一次。
     * <p>
     * 例外：评测类项（{@code item:eval:*}）的正文也是模板派生的（{@link #evalHint}），
     * 模板补了某个检查码之后要同步到存量项 —— 否则旧项会一直挂着兜底文案，
     * 不同检查码看起来就是"重复"的。人改过的正文（{@code decidedBy} 非空且不是 auto）不覆盖，
     * 与 {@link #persist} 同一口径。
     */
    private void refreshDerived() {
        List<AiQualityItem> all = itemRepository.findAllByOrderByCreatedAtDesc();
        if (all == null || all.isEmpty()) {
            return;
        }
        int touched = 0;
        for (AiQualityItem item : all) {
            String key = item.getDedupKey();
            if (!StringUtils.hasText(key)) {
                continue;
            }
            boolean changed;
            if (key.startsWith("item:eval:")) {
                String check = key.substring("item:eval:".length());
                changed = apply(item, kindOfCheck(check), appliesToForEval(check),
                        layersForEval(check), targetCodesOf(check));
                changed |= refreshEvalText(item, check);
            } else if (key.startsWith("item:metric:")) {
                Signature signature = Signature.parse(key.substring("item:metric:".length()));
                if (signature == null) {
                    continue;
                }
                changed = apply(item, signature.code, RULE_TARGETS,
                        List.of(AiQualityItem.LAYER_ACT), List.of(signature.code));
            } else {
                // manual / variant / suggestion 迁移来的：派生字段由人决定，不动
                continue;
            }
            if (changed) {
                itemRepository.save(item);
                touched++;
            }
        }
        if (touched > 0) {
            log.info("项派生字段归正：更新 {} 条", touched);
        }
    }

    /** 评测类项的正文随模板刷新；只改机器生成、未经人改过的正文。 */
    private boolean refreshEvalText(AiQualityItem item, String check) {
        boolean humanEdited = StringUtils.hasText(item.getDecidedBy())
                && !"auto".equals(item.getDecidedBy());
        if (humanEdited) {
            return false;
        }
        String text = clip(evalHint(check));
        if (text == null || text.equals(item.getText())) {
            return false;
        }
        item.setText(text);
        item.setTitle(text.length() > 40 ? text.substring(0, 40) : text);
        return true;
    }

    private static boolean apply(AiQualityItem item, String kind, List<String> appliesTo,
                                 List<String> layers, List<String> targetCodes) {
        boolean changed = false;
        if (!kind.equals(item.getKind())) {
            item.setKind(kind);
            changed = true;
        }
        if (!appliesTo.equals(item.getAppliesTo())) {
            item.setAppliesTo(appliesTo);
            changed = true;
        }
        if (!layers.equals(item.getLayers())) {
            item.setLayers(layers);
            changed = true;
        }
        if (!targetCodes.equals(item.getTargetCodes())) {
            item.setTargetCodes(targetCodes);
            changed = true;
        }
        String note = targetCodes.isEmpty() ? UNMEASURABLE_NOTE : null;
        if (note == null ? item.getEffectNote() != null : !note.equals(item.getEffectNote())) {
            item.setEffectNote(note);
            changed = true;
        }
        return changed;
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
            if (!AiQualityItem.KIND_PROP_TYPE.equals(code)
                    && !AiQualityItem.KIND_UNKNOWN_PROP.equals(code)) {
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
}
