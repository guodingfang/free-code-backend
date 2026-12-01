package com.free.ai.service.impl;

import com.free.ai.model.document.AiGenMetric;
import com.free.ai.model.document.AiQualitySuggestion;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiGenMetricRepository;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.semantic.ItemSelector;
import com.free.ai.repository.AiQualitySuggestionRepository;
import com.free.ai.service.EvalGrowthService;
import com.free.ai.service.QualitySuggestionService;
import com.free.ai.support.GenMetricAttribution;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 建议队列实现。
 * <p>
 * 两条原则：
 * <ol>
 *   <li><b>模板化，不让 LLM 自由写</b>：建议会被人照着执行，内容必须可读可审。
 *       让模型自由生成，等于把「改什么」交给一个不能解释的东西；</li>
 *   <li><b>必须带 targetDimension</b>：没有预期目标的建议无法验证，
 *       采纳完就断，闭环永远闭不上。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QualitySuggestionServiceImpl implements QualitySuggestionService {

    /** 效果观察期：7 天。太短会把波动当效果，太长则反馈太慢没人愿意用 */
    private static final int EFFECT_DAYS = 7;

    /** 判定"有效"的最小改善幅度：小于它按无效果算，避免把噪声记成成果 */
    private static final double MIN_EFFECT = 0.02;

    private final AiQualitySuggestionRepository repository;
    private final AiGenMetricRepository metricRepository;
    private final EvalGrowthService evalGrowthService;
    /** 采纳时创建生效项：这是「建议 → 注入」唯一的连接点 */
    private final AiQualityItemRepository itemRepository;
    private final ItemSelector itemSelector;

    @Override
    public Map<String, Object> generate(int days) {
        int window = Math.max(1, Math.min(days <= 0 ? 7 : days, 180));
        LocalDateTime since = LocalDateTime.now().minusDays(window);
        List<AiGenMetric> rows = safeQuery(since);
        Map<String, Object> attribution = GenMetricAttribution.aggregate(rows);
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) attribution.get("counts");
        @SuppressWarnings("unchecked")
        Map<String, List<Map<String, Object>>> evidence =
                (Map<String, List<Map<String, Object>>>) attribution.get("evidence");

        Map<String, Object> result = new LinkedHashMap<>();
        int created = 0;
        int refreshed = 0;
        int skipped = 0;
        List<AiQualitySuggestion> drafts = new ArrayList<>();

        // 桶 → 建议模板。阈值不是拍脑袋：单个桶少于 3 条不足以支撑一次改动，
        // 少于它只会制造噪音（改一条提示词要看 3 次失败才值得）。
        drafts.addAll(contractSuggestions(counts, evidence));
        drafts.addAll(resourceSuggestions(counts, evidence));
        drafts.addAll(structureSuggestions(counts, evidence));
        drafts.addAll(timeoutSuggestions(counts, evidence));

        for (AiQualitySuggestion draft : drafts) {
            AiQualitySuggestion existing = repository.findByDedupKey(draft.getDedupKey()).orElse(null);
            if (existing == null) {
                repository.save(draft);
                created++;
                continue;
            }
            if (AiQualitySuggestion.STATUS_PENDING.equals(existing.getStatus())) {
                // 已有的待处理建议只刷新证据与基线值：不新建，也不重置人的裁决
                existing.setEvidence(draft.getEvidence());
                existing.setBaselineValue(draft.getBaselineValue());
                repository.save(existing);
                refreshed++;
            } else {
                // 已裁决过的不再打扰：人已经表过态，重复弹同样的东西会让人无视整个队列
                skipped++;
            }
        }
        result.put("windowDays", window);
        result.put("created", created);
        result.put("refreshed", refreshed);
        result.put("skipped", skipped);
        result.put("candidates", drafts.size());
        return result;
    }

    @Override
    public List<Map<String, Object>> list(String status) {
        List<AiQualitySuggestion> rows = StringUtils.hasText(status)
                ? repository.findByStatusOrderByCreatedAtDesc(status)
                : repository.findTop50ByOrderByCreatedAtDesc();
        List<Map<String, Object>> result = new ArrayList<>();
        for (AiQualitySuggestion row : rows) {
            result.add(view(row));
        }
        return result;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put(AiQualitySuggestion.STATUS_PENDING,
                repository.countByStatus(AiQualitySuggestion.STATUS_PENDING));
        counts.put(AiQualitySuggestion.STATUS_ACCEPTED,
                repository.countByStatus(AiQualitySuggestion.STATUS_ACCEPTED));
        counts.put(AiQualitySuggestion.STATUS_IGNORED,
                repository.countByStatus(AiQualitySuggestion.STATUS_IGNORED));
        // 裁决分布只统计「已采纳」的建议：未采纳的谈不上效果
        Map<String, Integer> verdictCounts = new LinkedHashMap<>();
        for (String verdict : List.of(AiQualitySuggestion.VERDICT_PENDING,
                AiQualitySuggestion.VERDICT_EFFECTIVE,
                AiQualitySuggestion.VERDICT_NO_EFFECT,
                AiQualitySuggestion.VERDICT_WORSE,
                AiQualitySuggestion.VERDICT_UNKNOWN)) {
            verdictCounts.put(verdict, 0);
        }
        for (AiQualitySuggestion row : repository.findByStatusOrderByCreatedAtDesc(
                AiQualitySuggestion.STATUS_ACCEPTED)) {
            String key = StringUtils.hasText(row.getVerdict())
                    ? row.getVerdict() : AiQualitySuggestion.VERDICT_PENDING;
            verdictCounts.merge(key, 1, Integer::sum);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("counts", counts);
        result.put("verdicts", verdictCounts);
        return result;
    }

    @Override
    public Map<String, Object> decide(String id, Map<String, Object> body, String username) {
        AiQualitySuggestion suggestion = repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("建议不存在: " + id));
        String action = body == null ? null : text(body.get("action"));
        if (!"accept".equals(action) && !"ignore".equals(action)) {
            throw new IllegalArgumentException("action 只能是 accept / ignore");
        }
        if (!AiQualitySuggestion.STATUS_PENDING.equals(suggestion.getStatus())) {
            throw new IllegalStateException("建议已处理（" + suggestion.getStatus() + "），不能重复裁决");
        }
        LocalDateTime now = LocalDateTime.now();
        if ("accept".equals(action)) {
            suggestion.setStatus(AiQualitySuggestion.STATUS_ACCEPTED);
            // 采纳后开始计时：没有这个时间点，效果回写永远不知道该在什么时候比
            suggestion.setEffectDueAt(now.plusDays(EFFECT_DAYS));
            suggestion.setVerdict(AiQualitySuggestion.VERDICT_PENDING);
            suggestion.setBaselineValue(currentDimensionValue(suggestion.getTargetDimension()));
        } else {
            suggestion.setStatus(AiQualitySuggestion.STATUS_IGNORED);
            suggestion.setVerdict(AiQualitySuggestion.VERDICT_UNKNOWN);
        }
        suggestion.setDecidedBy(username);
        suggestion.setDecidedAt(now);
        repository.save(suggestion);
        // **可注入的建议在采纳时就变成一条生效项**，而不是只把状态改掉。
        // 这是「采纳即注入」能成立的关键：此前 decide(accept) 只写 status，
        // 于是"采纳了但生成行为一点没变"——建议队列 1 条挂了 6 天、采纳率 0，
        // 根因就是这里什么都不发生。
        // 只对 PROMPT_FIX / VARIANT_PROPOSAL 生效：另外三种（修契约 / 同步资源 /
        // 查超时）是"去别处修"的待办，不是注入物。
        String itemId = null;
        if ("accept".equals(action)) {
            itemId = createItemFromSuggestion(suggestion, body, username);
        }
        log.info("建议已{} id={} type={} by={} → item={}",
                "accept".equals(action) ? "采纳" : "忽略",
                id, suggestion.getType(), username, itemId);
        Map<String, Object> result = view(suggestion);
        if (itemId != null) {
            result.put("itemId", itemId);
        }
        return result;
    }

    /**
     * 采纳建议 → 创建一条生效项。
     * <p>
     * 正文的来源必须是**人给的**或**模板预填的**，不能让模型自由写：
     * 这条正文会被拼进每一次生成。请求体里没给 {@code text} 时，
     * 用 {@code suggestedText} 预填（前端可以直接确认），再没有就留空 ——
     * 空正文的项无法启用（{@code ItemService.decide} 会拦），这是刻意的：
     * "没有正文"等于"没有任何东西能进 prompt"。
     */
    private String createItemFromSuggestion(AiQualitySuggestion suggestion,
                                            Map<String, Object> body, String username) {
        // type 可能是 null（老数据 / 手工插入的记录）：switch 会对 null 抛 NPE，
        // 而这里抛出去会让"采纳"整体失败 —— 人已经把建议标成已采纳了，
        // 不该因为建不了项而回滚成 5000。
        String suggestionType = suggestion.getType();
        if (suggestionType == null) {
            return null;
        }
        String type = switch (suggestionType) {
            case AiQualitySuggestion.TYPE_PROMPT_FIX -> AiQualityItem.TYPE_RULE;
            case AiQualitySuggestion.TYPE_VARIANT_PROPOSAL -> AiQualityItem.TYPE_VARIANT;
            default -> null;
        };
        if (type == null) {
            return null;
        }
        String given = body == null ? null : text(body.get("text"));
        String text = given != null ? given : text(body == null ? null : body.get("suggestedText"));
        try {
            AiQualityItem item = new AiQualityItem();
            item.setDedupKey("item:suggestion:" + suggestion.getDedupKey());
            item.setType(type);
            item.setKind(AiQualityItem.KIND_REQUIREMENT);
            item.setSource(AiQualityItem.SOURCE_AUTO_SUGGESTION);
            item.setTitle(suggestion.getTitle());
            item.setText(text);
            item.setNote(suggestion.getAction() == null ? null : suggestion.getAction());
            item.setLayers(AiQualityItem.TYPE_VARIANT.equals(type)
                    ? List.of(AiQualityItem.LAYER_PLAN, AiQualityItem.LAYER_ACT)
                    : List.of(AiQualityItem.LAYER_ACT));
            item.setAppliesTo(AiQualityItem.TYPE_VARIANT.equals(type)
                    ? List.of("page_generate", "page_modify", "page_generate_from_plan", "page_plan")
                    : List.of("page_generate", "page_modify", "page_generate_from_plan"));
            item.setWhenKeywords(List.of());
            item.setTargetDimension(suggestion.getTargetDimension());
            item.setBaselineRate(suggestion.getBaselineValue());
            item.setEvidenceCount(0);
            item.setEvidenceDays(0);
            item.setTargetCodes(List.of());
            item.setEffectNote("来自改进建议；效果需人工前后对比（该维度没有可度量的线上错误码）");
            // 人已经采纳过这条建议，所以项直接生效；但**没有正文时无法注入**，
            // 那种情况留在 pending，等人补一句。
            boolean injectable = text != null && text.length() >= 6;
            item.setStatus(injectable
                    ? AiQualityItem.STATUS_ACTIVE : AiQualityItem.STATUS_PENDING);
            item.setVerdict(AiQualityItem.VERDICT_PENDING);
            item.setVersion(1);
            item.setDecidedBy(username);
            item.setCreatedAt(LocalDateTime.now());
            if (injectable) {
                item.setActivatedAt(item.getCreatedAt());
            }
            itemRepository.save(item);
            itemSelector.invalidate();
            return item.getId();
        } catch (RuntimeException e) {
            // 建项失败不能让"采纳"整体失败：建议的状态已经改了，人看到的是已采纳。
            // 这里只记日志，并把 itemId 留空 —— 前端据此提示"需要手动补一条"。
            log.warn("从建议创建项失败 suggestionId={}: {}", suggestion.getId(), e.getMessage());
            return null;
        }
    }

    @Override
    public Map<String, Object> writebackEffects() {
        LocalDateTime now = LocalDateTime.now();
        List<AiQualitySuggestion> due = repository.findByStatusAndEffectDueAtBefore(
                AiQualitySuggestion.STATUS_ACCEPTED, now);
        int effective = 0;
        int noEffect = 0;
        int worse = 0;
        for (AiQualitySuggestion suggestion : due) {
            Double current = currentDimensionValue(suggestion.getTargetDimension());
            suggestion.setEffectValue(current);
            suggestion.setEffectCheckedAt(now);
            suggestion.setVerdict(verdictOf(suggestion.getBaselineValue(), current));
            repository.save(suggestion);
            switch (suggestion.getVerdict()) {
                case AiQualitySuggestion.VERDICT_EFFECTIVE -> effective++;
                case AiQualitySuggestion.VERDICT_WORSE -> worse++;
                default -> noEffect++;
            }
            log.info("建议效果回写 id={} 维度={} {} → {} 裁决={}", suggestion.getId(),
                    suggestion.getTargetDimension(), suggestion.getBaselineValue(),
                    current, suggestion.getVerdict());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checked", due.size());
        result.put("effective", effective);
        result.put("noEffect", noEffect);
        result.put("worse", worse);
        return result;
    }

    @Override
    public AiQualitySuggestion detail(String id) {
        return repository.findById(id).orElse(null);
    }

    // ------------------------------------------------------------------ 模板

    /**
     * 契约偏差 → 修契约。
     * <p>
     * 这类问题的特征是"模型写法一致、契约声明不同"——修契约比改提示词更根本：
     * 提示词只能让模型绕开，改契约能让所有后续生成都对。
     */
    private List<AiQualitySuggestion> contractSuggestions(
            Map<String, Integer> counts, Map<String, List<Map<String, Object>>> evidence) {
        List<AiQualitySuggestion> result = new ArrayList<>();
        int hit = countOf(counts, GenMetricAttribution.CONTRACT);
        if (hit < 3) {
            return result;
        }
        result.add(draft(
                AiQualitySuggestion.TYPE_CONTRACT_FIX,
                "contract:" + GenMetricAttribution.CONTRACT,
                "契约声明与模型写法不一致（" + hit + " 次）",
                evidenceText(evidence, GenMetricAttribution.CONTRACT),
                "按观测修正组件契约（reconcile）。修契约能让后续所有生成都对，"
                        + "而改提示词只能让模型绕开这一处",
                "{\"action\":\"reconcile\",\"minSamples\":10}",
                "structureRate",
                scoreOf(counts, hit)));
        return result;
    }

    /**
     * 资源不可解析 → 交给资源维护方，不该让模型背锅。
     * <p>
     * 这类建议刻意不写"改提示词"：资源没同步时，再强的提示词也写不对，
     * 硬让模型绕开只会得到一个"能跑但没数据"的空壳页面。
     */
    private List<AiQualitySuggestion> resourceSuggestions(
            Map<String, Integer> counts, Map<String, List<Map<String, Object>>> evidence) {
        List<AiQualitySuggestion> result = new ArrayList<>();
        int hit = countOf(counts, GenMetricAttribution.RESOURCE);
        if (hit < 3) {
            return result;
        }
        result.add(draft(
                AiQualitySuggestion.TYPE_RESOURCE_SYNC,
                "resource:" + GenMetricAttribution.RESOURCE,
                "资源引用查不到（" + hit + " 次）",
                evidenceText(evidence, GenMetricAttribution.RESOURCE),
                "确认数据源/字典是否已发布并同步到知识域；这类失败通常不是模型写错，"
                        + "而是资源还没同步或已下线",
                "{\"action\":\"sync-resources\"}",
                // 目标维度必须是 growth summary 里**真实存在**的字段。
                // 这里原来写的是 dataBindingRate —— 而 summary 从来没有这个字段，
                // 于是 currentDimensionValue 永远返回 null，这条建议的效果永远判 unknown。
                // 那等于"采纳后永远不知道有没有用"，比不写目标维度更糟：它会让人以为
                // 闭环在转。资源不可解析产生的校验错误会直接抬高零错率的分母，
                // 所以用 structureRate 是当时就能算出来的最接近的口径。
                "structureRate",
                scoreOf(counts, hit)));
        return result;
    }

    /**
     * 结构失败 → 加固提示词或校验前置。
     * <p>
     * 与契约区分：结构失败是"模型没按 schema 出东西"，契约偏差是"schema 本身写错了"。
     * 两者的修法完全不同，混在一起会让人一直修错地方。
     */
    private List<AiQualitySuggestion> structureSuggestions(
            Map<String, Integer> counts, Map<String, List<Map<String, Object>>> evidence) {
        List<AiQualitySuggestion> result = new ArrayList<>();
        int hit = countOf(counts, GenMetricAttribution.STRUCTURE);
        if (hit < 3) {
            return result;
        }
        result.add(draft(
                AiQualitySuggestion.TYPE_PROMPT_FIX,
                "structure:" + GenMetricAttribution.STRUCTURE,
                "结构校验失败（" + hit + " 次）",
                evidenceText(evidence, GenMetricAttribution.STRUCTURE),
                "提出一条变体，把高频失败的结构约束写进附加要求；先用规则试跑验证影响面，再跑 A/B",
                "{\"action\":\"propose-variant\"}",
                "structureRate",
                scoreOf(counts, hit)));
        return result;
    }

    /**
     * 超时 → 预算或性能问题，不是提示词问题。
     * <p>
     * 单独成桶的意义就在这：如果超时被归到"结构失败"，整个团队会去调 prompt，
     * 而真正该做的是看上游耗时和预算设置。
     */
    private List<AiQualitySuggestion> timeoutSuggestions(
            Map<String, Integer> counts, Map<String, List<Map<String, Object>>> evidence) {
        List<AiQualitySuggestion> result = new ArrayList<>();
        int hit = countOf(counts, GenMetricAttribution.TIMEOUT);
        if (hit < 3) {
            return result;
        }
        result.add(draft(
                AiQualitySuggestion.TYPE_CONFIG_FIX,
                "timeout:" + GenMetricAttribution.TIMEOUT,
                "生成超时（" + hit + " 次）",
                evidenceText(evidence, GenMetricAttribution.TIMEOUT),
                "检查上游耗时与 stream-timeout / 修复预算配比；超时是预算问题，"
                        + "改提示词不会有改善",
                "{\"action\":\"check-timeout\"}",
                "successRate",
                scoreOf(counts, hit)));
        return result;
    }

    private AiQualitySuggestion draft(String type, String dedupKey, String title, String evidence,
                                      String action, String payload, String dimension,
                                      double estimateBaseline) {
        AiQualitySuggestion suggestion = new AiQualitySuggestion();
        suggestion.setType(type);
        suggestion.setDedupKey(dedupKey);
        suggestion.setTitle(title);
        suggestion.setEvidence(evidence);
        suggestion.setAction(action);
        suggestion.setActionPayload(payload);
        suggestion.setTargetDimension(dimension);
        // 基线值优先取**真实指标值**（growth summary 里的同名维度）。
        // 早期用"1 - 该桶占比"当估算，结果结构失败 11/11 时算出 structureRate=0.0，
        // 而实际是 0.96 —— 效果回写会拿这个 0 当起点，于是一次本来就有效的改动
        // 也会被判成"大幅改善"，闭环就成了自欺欺人。
        Double real = currentDimensionValue(dimension);
        suggestion.setBaselineValue(real != null ? real : estimateBaseline);
        suggestion.setStatus(AiQualitySuggestion.STATUS_PENDING);
        suggestion.setVerdict(AiQualitySuggestion.VERDICT_PENDING);
        suggestion.setCreatedAt(LocalDateTime.now());
        return suggestion;
    }

    // ------------------------------------------------------------------ 工具

    /** 目标维度当前值：全部从 growth summary 取，不再另建口径 */
    private Double currentDimensionValue(String dimension) {
        if (!StringUtils.hasText(dimension)) {
            return null;
        }
        try {
            Map<String, Object> summary = evalGrowthService.summary(EFFECT_DAYS, "page_", false);
            Object value = summary.get(dimension);
            return value instanceof Number n ? n.doubleValue() : null;
        } catch (RuntimeException e) {
            log.warn("读取维度 {} 失败: {}", dimension, e.getMessage());
            return null;
        }
    }

    /**
     * 裁决：改善 ≥ MIN_EFFECT 算有效，跌 ≥ MIN_EFFECT 算更差，其余按无效果。
     * <p>
     * 阈值不能是 0：质量指标本来就有日间波动，零阈值会把噪声全记成"有效"，
     * 于是"效果回写"变成一台自我表扬的机器。
     */
    private static String verdictOf(Double before, Double after) {
        if (before == null || after == null) {
            return AiQualitySuggestion.VERDICT_UNKNOWN;
        }
        double delta = after - before;
        if (delta >= MIN_EFFECT) {
            return AiQualitySuggestion.VERDICT_EFFECTIVE;
        }
        if (delta <= -MIN_EFFECT) {
            return AiQualitySuggestion.VERDICT_WORSE;
        }
        return AiQualitySuggestion.VERDICT_NO_EFFECT;
    }

    private List<AiGenMetric> safeQuery(LocalDateTime since) {
        try {
            List<AiGenMetric> rows =
                    metricRepository.findTop2000ByCreatedAtAfterOrderByCreatedAtAsc(since);
            if (rows == null) {
                return List.of();
            }
            return rows.stream()
                    .filter(row -> !"eval_daily_selfcheck".equals(row.getScene()))
                    .filter(row -> !AiGenMetric.SOURCE_EVAL.equals(row.getSource()))
                    .toList();
        } catch (RuntimeException e) {
            log.warn("建议生成查询指标失败: {}", e.getMessage());
            return List.of();
        }
    }

    private static int countOf(Map<String, Integer> counts, String bucket) {
        return counts == null || counts.get(bucket) == null ? 0 : counts.get(bucket);
    }

    /** 基线值用该桶占比的补数近似：桶占 20% → 结构合法率约 80% */
    private static double scoreOf(Map<String, Integer> counts, int bucketCount) {
        int total = counts == null ? 0 : counts.values().stream().mapToInt(Integer::intValue).sum();
        if (total <= 0) {
            return 0d;
        }
        return Math.round((1d - (double) bucketCount / total) * 10000d) / 10000d;
    }

    private static String evidenceText(Map<String, List<Map<String, Object>>> evidence, String bucket) {
        List<Map<String, Object>> items = evidence == null ? null : evidence.get(bucket);
        if (items == null || items.isEmpty()) {
            return "（无明细）";
        }
        StringBuilder builder = new StringBuilder();
        int index = 0;
        for (Map<String, Object> item : items) {
            if (index++ > 0) {
                builder.append("；");
            }
            builder.append(item.get("item")).append(" ×").append(item.get("count"));
            if (index >= 3) {
                break;
            }
        }
        return builder.toString();
    }

    private Map<String, Object> view(AiQualitySuggestion suggestion) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", suggestion.getId());
        result.put("type", suggestion.getType());
        result.put("title", suggestion.getTitle());
        result.put("evidence", suggestion.getEvidence());
        result.put("action", suggestion.getAction());
        result.put("actionPayload", suggestion.getActionPayload());
        result.put("targetDimension", suggestion.getTargetDimension());
        result.put("baselineValue", suggestion.getBaselineValue());
        result.put("effectValue", suggestion.getEffectValue());
        // 效果差值单独给：页面直接显示"+8.2pt"比让人自己算两个数好
        result.put("effectDelta", suggestion.getBaselineValue() == null
                || suggestion.getEffectValue() == null ? null
                : Math.round((suggestion.getEffectValue() - suggestion.getBaselineValue())
                * 10000d) / 10000d);
        result.put("verdict", suggestion.getVerdict());
        result.put("status", suggestion.getStatus());
        result.put("decidedBy", suggestion.getDecidedBy());
        result.put("decidedAt", suggestion.getDecidedAt());
        result.put("effectDueAt", suggestion.getEffectDueAt());
        result.put("effectCheckedAt", suggestion.getEffectCheckedAt());
        result.put("createdAt", suggestion.getCreatedAt());
        return result;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }
}
