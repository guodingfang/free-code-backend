package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.semantic.ItemSelector;
import com.free.ai.semantic.ItemConflictDetector;
import com.free.ai.service.ItemMinerService;
import com.free.ai.service.ItemService;
import com.free.ai.support.AiJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 项台账实现。
 * <p>
 * 两条纪律：
 * <ol>
 *   <li><b>正文必须可读</b>。这里的东西会拼进每一次生成；历史上出现过"全 {@code ?}"的
 *       变体被自动采纳后污染所有输出，而指标完全看不出来。所以创建与启用两处都拦一道。</li>
 *   <li><b>状态机不许跳</b>。pending 只能 activate / ignore；active 只能 retire；
 *       retired 不可复活（要复活请新建一条，留下"为什么退役"的记录）。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ItemServiceImpl implements ItemService {

    /** 正文最少可读字符数：太短的话"别写 X"都能被当成规则 */
    private static final int MIN_TEXT_CHARS = 6;

    /** 单句规则的长度上限（与挖掘器的模板一致） */
    private static final int MAX_RULE_CHARS = 120;
    /** 整段变体的长度上限（与 {@code ai.variants.max-inject-chars} 一致） */
    private static final int MAX_VARIANT_CHARS = 2000;

    private final AiQualityItemRepository repository;
    private final ItemMinerService miner;
    private final ItemSelector selector;
    private final AiJson aiJson;
    private final AiProperties properties;

    // ------------------------------------------------------------------ 读

    @Override
    public List<Map<String, Object>> list(String status, String type, String source) {
        List<AiQualityItem> rows;
        if (StringUtils.hasText(status) && StringUtils.hasText(type)) {
            rows = repository.findByStatusAndTypeOrderByCreatedAtDesc(status, type);
        } else if (StringUtils.hasText(status) && StringUtils.hasText(source)) {
            rows = repository.findByStatusAndSourceOrderByCreatedAtDesc(status, source);
        } else if (StringUtils.hasText(status)) {
            rows = repository.findByStatusOrderByCreatedAtDesc(status);
        } else if (StringUtils.hasText(type)) {
            rows = repository.findByTypeOrderByCreatedAtDesc(type);
        } else if (StringUtils.hasText(source)) {
            rows = repository.findBySourceOrderByCreatedAtDesc(source);
        } else {
            rows = repository.findAllByOrderByCreatedAtDesc();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (AiQualityItem row : rows) {
            result.add(view(row));
        }
        return result;
    }

    @Override
    public Map<String, Object> detail(String id) {
        return repository.findById(id).map(this::view).orElse(null);
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> counts = new LinkedHashMap<>();
        for (String status : List.of(AiQualityItem.STATUS_PENDING, AiQualityItem.STATUS_ACTIVE,
                AiQualityItem.STATUS_RETIRED)) {
            counts.put(status, repository.countByStatus(status));
        }
        // 按来源分：页面上"自动挖的 vs 人写的"要能分开看
        Map<String, Object> bySource = new LinkedHashMap<>();
        for (String source : List.of(AiQualityItem.SOURCE_AUTO_METRIC,
                AiQualityItem.SOURCE_AUTO_EVAL, AiQualityItem.SOURCE_AUTO_SUGGESTION,
                AiQualityItem.SOURCE_MANUAL)) {
            bySource.put(source, repository.countByStatusAndSource(
                    AiQualityItem.STATUS_ACTIVE, source));
        }
        Map<String, Integer> verdicts = new LinkedHashMap<>();
        for (String verdict : List.of(AiQualityItem.VERDICT_PENDING,
                AiQualityItem.VERDICT_EFFECTIVE, AiQualityItem.VERDICT_NO_EFFECT,
                AiQualityItem.VERDICT_WORSE, AiQualityItem.VERDICT_UNMEASURABLE,
                AiQualityItem.VERDICT_UNKNOWN)) {
            verdicts.put(verdict, 0);
        }
        for (AiQualityItem row : repository.findByStatusOrderByCreatedAtDesc(AiQualityItem.STATUS_ACTIVE)) {
            String key = StringUtils.hasText(row.getVerdict())
                    ? row.getVerdict() : AiQualityItem.VERDICT_PENDING;
            verdicts.merge(key, 1, Integer::sum);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("counts", counts);
        result.put("activeBySource", bySource);
        result.put("verdicts", verdicts);
        result.put("enabled", properties.getLessons() != null && properties.getLessons().isEnabled());
        return result;
    }

    // ------------------------------------------------------------------ 写

    @Override
    public AiQualityItem create(Map<String, Object> body, String username) {
        String text = asText(body, "text");
        assertMeaningful(text);
        String type = normalizeType(asText(body, "type"));
        assertTextFitsType(type, text);

        AiQualityItem item = new AiQualityItem();
        item.setDedupKey("item:manual:" + UUID.randomUUID());
        item.setType(type);
        item.setKind(AiQualityItem.KIND_REQUIREMENT);
        item.setSource(AiQualityItem.SOURCE_MANUAL);
        item.setTitle(defaultTitle(asText(body, "title"), text));
        item.setText(text);
        item.setNote(asText(body, "note"));
        item.setLayers(defaultLayers(body, type));
        item.setAppliesTo(defaultAppliesTo(body, item.getLayers()));
        item.setWhenKeywords(asList(body, "whenKeywords"));
        item.setComponent(asText(body, "component"));
        item.setPropPath(asText(body, "propPath"));
        item.setTargetCodes(asList(body, "targetCodes"));
        item.setTargetDimension(asText(body, "targetDimension"));
        // 手动项没有证据：人本身就是证据
        item.setEvidenceCount(0);
        item.setEvidenceDays(0);
        // **直接生效**：人明确要的东西没有"待处理"这一步
        item.setStatus(AiQualityItem.STATUS_ACTIVE);
        item.setVerdict(AiQualityItem.VERDICT_PENDING);
        item.setVersion(1);
        item.setDecidedBy(StringUtils.hasText(username) ? username : "manual");
        item.setCreatedAt(LocalDateTime.now());
        item.setActivatedAt(item.getCreatedAt());
        repository.save(item);
        selector.invalidate();
        log.info("手动新增项 id={} type={} layers={} by={}",
                item.getId(), type, item.getLayers(), item.getDecidedBy());
        return item;
    }

    @Override
    public AiQualityItem update(String id, Map<String, Object> body, String username) {
        AiQualityItem item = repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("项不存在: " + id));
        // 自动项的正文由挖掘器维护，人改了会被下一次挖掘覆盖 —— 所以只允许改手动项，
        // 或者处于 pending 的自动项（那种还没有生效，改了没有副作用）
        boolean editable = AiQualityItem.SOURCE_MANUAL.equals(item.getSource())
                || AiQualityItem.STATUS_PENDING.equals(item.getStatus());
        if (!editable) {
            throw new IllegalStateException(
                    "只有手动创建的项或待处理的项可以编辑；自动项的正文由挖掘器维护");
        }
        String text = asText(body, "text");
        if (StringUtils.hasText(text)) {
            assertMeaningful(text);
            assertTextFitsType(item.getType(), text);
            item.setText(text);
        }
        String title = asText(body, "title");
        if (StringUtils.hasText(title)) {
            item.setTitle(title);
        }
        String note = asText(body, "note");
        if (note != null) {
            item.setNote(note);
        }
        if (body != null && body.containsKey("layers")) {
            item.setLayers(defaultLayers(body, item.getType()));
        }
        if (body != null && body.containsKey("appliesTo")) {
            item.setAppliesTo(defaultAppliesTo(body, item.getLayers()));
        }
        if (body != null && body.containsKey("whenKeywords")) {
            item.setWhenKeywords(asList(body, "whenKeywords"));
        }
        item.setVersion(item.getVersion() == null ? 1 : item.getVersion() + 1);
        item.setDecidedBy(StringUtils.hasText(username) ? username : item.getDecidedBy());
        repository.save(item);
        selector.invalidate();
        return item;
    }

    @Override
    public AiQualityItem decide(String id, String action, String text, String reason, String username) {
        AiQualityItem item = repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("项不存在: " + id));
        String normalized = action == null ? "" : action.trim();
        LocalDateTime now = LocalDateTime.now();

        if (StringUtils.hasText(text)) {
            assertMeaningful(text);
            assertTextFitsType(item.getType(), text);
            item.setText(text);
        }

        switch (normalized) {
            case "activate" -> {
                if (AiQualityItem.STATUS_RETIRED.equals(item.getStatus())) {
                    throw new IllegalStateException("已停用的项不能直接启用，请重新挖取或新建一条");
                }
                // **采纳即注入的前提**：pending 的项可能还没有可注入正文
                // （例如"提出一条变体"这种待办）。没有正文就没有任何东西能进 prompt，
                // 所以这里必须拦，并要求调用方补 text。
                assertMeaningful(item.getText());
                item.setStatus(AiQualityItem.STATUS_ACTIVE);
                item.setActivatedAt(now);
                item.setRetiredAt(null);
                item.setRetiredReason(null);
                item.setVerdict(AiQualityItem.VERDICT_PENDING);
                item.setVersion(item.getVersion() == null ? 1 : item.getVersion() + 1);
            }
            case "retire" -> {
                if (AiQualityItem.STATUS_RETIRED.equals(item.getStatus())) {
                    throw new IllegalStateException("该已停用");
                }
                item.setStatus(AiQualityItem.STATUS_RETIRED);
                item.setRetiredAt(now);
                item.setRetiredReason(StringUtils.hasText(reason) ? reason : "manual");
            }
            case "ignore" -> {
                if (!AiQualityItem.STATUS_PENDING.equals(item.getStatus())) {
                    throw new IllegalStateException("只有待处理的项可以忽略");
                }
                item.setStatus(AiQualityItem.STATUS_RETIRED);
                item.setRetiredAt(now);
                item.setRetiredReason("ignored");
            }
            default -> throw new IllegalArgumentException(
                    "action 只能是 activate / retire / ignore，收到: " + action);
        }
        item.setDecidedBy(StringUtils.hasText(username) ? username : "manual");
        repository.save(item);
        // 变更后立刻失效缓存，否则"激活了但不生效"会让人以为是 bug
        selector.invalidate();
        log.info("项已{} id={} type={} by={}", normalized, id, item.getType(), item.getDecidedBy());
        return item;
    }

    @Override
    public Map<String, Object> decideBatch(List<String> ids, String action, String username) {
        List<Map<String, Object>> results = new ArrayList<>();
        int succeeded = 0;
        int failed = 0;
        List<String> targets = ids == null ? List.of() : ids;
        for (String id : targets) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            try {
                AiQualityItem item = decide(id, action, null, null, username);
                row.put("ok", true);
                row.put("status", item.getStatus());
                succeeded++;
            } catch (IllegalArgumentException | IllegalStateException e) {
                // 单条失败不影响其余：这是批量操作，不是事务。
                // 整体回滚会让人"点一次全没了"，而失败原因往往只是状态已变。
                row.put("ok", false);
                row.put("message", e.getMessage());
                failed++;
            }
            results.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", targets.size());
        result.put("succeeded", succeeded);
        result.put("failed", failed);
        result.put("results", results);
        return result;
    }

    // ------------------------------------------------------------------ 预览与 Agent 拉取

    @Override
    public Map<String, Object> preview(String layer, String scene, String message, Object pageSchema) {
        AiProperties.Lessons config = properties.getLessons();
        String effectiveLayer = StringUtils.hasText(layer) ? layer.trim() : AiQualityItem.LAYER_ACT;
        String effectiveScene = StringUtils.hasText(scene) ? scene.trim() : defaultScene(effectiveLayer);
        int max = config == null ? 5 : Math.max(1, config.getMaxLessons());
        JsonNode schema = pageSchema == null ? null : aiJson.valueToTree(pageSchema);

        List<AiQualityItem> selected = selector.select(
                effectiveLayer, effectiveScene, message, schema, max);
        List<Map<String, Object>> rows = new ArrayList<>();
        int chars = 0;
        for (AiQualityItem item : selected) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.getId());
            row.put("type", item.getType());
            row.put("kind", item.getKind());
            row.put("source", item.getSource());
            row.put("text", item.getText());
            row.put("targetCodes", item.getTargetCodes());
            row.put("injectionCount", item.getInjectionCount());
            rows.add(row);
            if (item.getText() != null) {
                chars += item.getText().length();
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("layer", effectiveLayer);
        result.put("scene", effectiveScene);
        result.put("maxLessons", max);
        result.put("count", rows.size());
        result.put("chars", chars);
        result.put("lessons", rows);

        // 冲突检测：同时注入两条互相矛盾的项时，模型会二选一（不可预测），
        // 而页面上两条都显示"生效中"。这里只报告，不阻止 —— 判定一定有误报，
        // 自动阻止会让人学会关掉这个功能。
        List<Map<String, Object>> conflicts = new ArrayList<>();
        for (ItemConflictDetector.Conflict conflict : ItemConflictDetector.detect(selected)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("aId", conflict.aId());
            row.put("bId", conflict.bId());
            row.put("reason", conflict.reason());
            conflicts.add(row);
        }
        result.put("conflicts", conflicts);
        // 预览不写库、不计数：它是"看一下"，如果它自己也消耗注入次数，
        // 效果回写的分母就会被人为放大。
        return result;
    }

    @Override
    public List<Map<String, Object>> activeForLayer(String layer) {
        String effectiveLayer = StringUtils.hasText(layer) ? layer.trim() : AiQualityItem.LAYER_ACT;
        AiProperties.Lessons config = properties.getLessons();
        int max = config == null ? 5 : Math.max(1, config.getMaxLessons());
        int budget = config == null ? 600 : config.getMaxReasonChars();
        List<Map<String, Object>> rows = new ArrayList<>();
        int chars = 0;
        for (AiQualityItem item : selector.activeItems()) {
            if (rows.size() >= max) {
                break;
            }
            if (!ItemSelector.injectsToLayer(item, effectiveLayer)) {
                continue;
            }
            String scene = AiQualityItem.LAYER_REASON.equals(effectiveLayer) ? "agent" : null;
            if (!ItemSelector.appliesTo(item, effectiveLayer, scene)) {
                continue;
            }
            String text = item.getText() == null ? "" : item.getText().trim();
            if (text.isEmpty() || chars + text.length() > budget) {
                continue;
            }
            chars += text.length();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.getId());
            row.put("text", text);
            rows.add(row);
        }
        return rows;
    }

    @Override
    public Map<String, Object> refresh(int days) {
        Map<String, Object> result = miner.mine(days);
        selector.invalidate();
        return result;
    }

    // ------------------------------------------------------------------ 校验与默认值

    private static String defaultScene(String layer) {
        return switch (layer == null ? "" : layer) {
            case AiQualityItem.LAYER_PLAN -> "page_plan";
            case AiQualityItem.LAYER_REASON -> "agent";
            default -> "page_generate_from_plan";
        };
    }

    private static String normalizeType(String type) {
        if (!StringUtils.hasText(type)) {
            return AiQualityItem.TYPE_RULE;
        }
        String value = type.trim().toUpperCase();
        return switch (value) {
            case AiQualityItem.TYPE_VARIANT -> AiQualityItem.TYPE_VARIANT;
            case AiQualityItem.TYPE_EXEMPLAR -> AiQualityItem.TYPE_EXEMPLAR;
            default -> AiQualityItem.TYPE_RULE;
        };
    }

    /** 规则是单句、变体可长：两者上限不同，混用会让"120 字"这条约束失去意义 */
    private static void assertTextFitsType(String type, String text) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        int max = AiQualityItem.TYPE_VARIANT.equals(type) ? MAX_VARIANT_CHARS : MAX_RULE_CHARS;
        if (text.length() > max) {
            throw new IllegalArgumentException(
                    "正文 " + text.length() + " 字超过 " + type + " 的上限 " + max
                            + "；请精简，或改成 VARIANT 类型");
        }
    }

    /**
     * 可读性闸门：至少要有若干个字母/数字/汉字。
     * <p>
     * 只数"非空白字符"是不够的：一串 {@code ?} 或 {@code ***} 长度也够，
     * 但它注入之后模型读到的是一段噪声 —— 历史上这种内容通过过 A/B 并被自动采纳。
     */
    static void assertMeaningful(String text) {
        if (!StringUtils.hasText(text)) {
            throw new IllegalArgumentException("正文不能为空：待处理的项没有正文，采纳时必须补一句");
        }
        int readable = 0;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i))) {
                readable++;
            }
        }
        if (readable < MIN_TEXT_CHARS) {
            throw new IllegalArgumentException("正文没有可读内容（疑似编码损坏），拒绝保存");
        }
    }

    private static String defaultTitle(String title, String text) {
        if (StringUtils.hasText(title)) {
            return title.trim();
        }
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String single = text.replaceAll("\\s+", " ").trim();
        return single.length() > 40 ? single.substring(0, 40) : single;
    }

    /**
     * 默认投递层。
     * <p>
     * 变体默认进 plan + act（它是"页面该怎么写"的整段指令，规划阶段就该生效）；
     * 规则默认只进 act（最保守 —— 进 plan 会改变规划，进 reason 会挤占决策预算）。
     * 调用方显式给了就用给的。
     */
    private static List<String> defaultLayers(Map<String, Object> body, String type) {
        List<String> given = asList(body, "layers");
        if (!given.isEmpty()) {
            return given.stream().filter(AiQualityItem::isKnownLayer).toList();
        }
        return AiQualityItem.TYPE_VARIANT.equals(type)
                ? List.of(AiQualityItem.LAYER_PLAN, AiQualityItem.LAYER_ACT)
                : List.of(AiQualityItem.LAYER_ACT);
    }

    /** 场景白名单：没给就按层推导 —— reason 只服务 agent，其余覆盖四个页面场景 */
    private static List<String> defaultAppliesTo(Map<String, Object> body, List<String> layers) {
        List<String> given = asList(body, "appliesTo");
        if (!given.isEmpty()) {
            return given;
        }
        if (layers.contains(AiQualityItem.LAYER_REASON) && layers.size() == 1) {
            return List.of("agent");
        }
        // 需求类（进 plan）要覆盖 page_plan；只进 act 的覆盖四个页面场景
        return layers.contains(AiQualityItem.LAYER_PLAN)
                ? List.of("page_generate", "page_modify", "page_generate_from_plan", "page_plan")
                : List.of("page_generate", "page_modify", "page_generate_from_plan", "page_repair");
    }

    private static String asText(Map<String, Object> body, String key) {
        if (body == null) {
            return null;
        }
        Object value = body.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static List<String> asList(Map<String, Object> body, String key) {
        if (body == null) {
            return List.of();
        }
        Object raw = body.get(key);
        if (raw instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    result.add(String.valueOf(item).trim());
                }
            }
            return result;
        }
        return List.of();
    }

    // ------------------------------------------------------------------ 视图

    private Map<String, Object> view(AiQualityItem item) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", item.getId());
        row.put("dedupKey", item.getDedupKey());
        row.put("type", item.getType());
        row.put("kind", item.getKind());
        row.put("source", item.getSource());
        row.put("status", item.getStatus());
        row.put("title", item.getTitle());
        row.put("text", item.getText());
        row.put("note", item.getNote());
        row.put("layers", item.getLayers());
        row.put("appliesTo", item.getAppliesTo());
        row.put("whenKeywords", item.getWhenKeywords());
        row.put("component", item.getComponent());
        row.put("propPath", item.getPropPath());
        row.put("evidence", item.getEvidence());
        row.put("evidenceCount", item.getEvidenceCount());
        row.put("evidenceDays", item.getEvidenceDays());
        row.put("targetCodes", item.getTargetCodes());
        row.put("targetDimension", item.getTargetDimension());
        row.put("effectNote", item.getEffectNote());
        row.put("injectionCount", item.getInjectionCount());
        row.put("lastInjectedAt", item.getLastInjectedAt());
        row.put("baselineRate", item.getBaselineRate());
        row.put("effectRate", item.getEffectRate());
        row.put("effectSamples", item.getEffectSamples());
        // 差值单独给：页面直接显示"+8.2pt"比让人自己算两个数好（与建议队列一致）
        row.put("effectDelta", item.getBaselineRate() == null || item.getEffectRate() == null
                ? null
                : Math.round((item.getEffectRate() - item.getBaselineRate()) * 10000d) / 10000d);
        row.put("verdict", item.getVerdict());
        row.put("verdictAt", item.getVerdictAt());
        row.put("effectiveStreak", item.getEffectiveStreak());
        row.put("decidedBy", item.getDecidedBy());
        row.put("createdAt", item.getCreatedAt());
        row.put("activatedAt", item.getActivatedAt());
        row.put("retiredAt", item.getRetiredAt());
        row.put("retiredReason", item.getRetiredReason());
        row.put("version", item.getVersion());
        return row;
    }
}
