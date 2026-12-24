package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.semantic.AssetGateway;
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
 *       <b>retired 可以重新 activate</b>（复活）。</li>
 * </ol>
 * <p>
 * 关于第 2 条的后半句：一开始我把复活禁掉了，理由是"要留下为什么退役的记录"。
 * 这个理由站不住 ——
 * <ul>
 *   <li>{@code effect-regression} 是机器按 30 个样本的相关性自动停的，完全可能误判，
 *       而人没有入口纠正。这违背"最终由人决定"；</li>
 *   <li>{@code dedupKey} 是稳定的，挖掘器再次命中同一条只刷新证据、不动 status，
 *       所以"重新挖取"根本不会复活它；"新建一条"又会造出正文相同、dedupKey 不同的重复项。</li>
 * </ul>
 * 现在改成：允许复活 + <b>重置观测窗口</b>（否则旧基线会让它第二天又被机器停掉，
 * 变成人和机器的拉锯）+ 每次变更写进 {@code history}。审计性靠记录保证，不靠禁功能保证。
 * 唯一仍禁止的是 {@code graduated}（已固化进 system.md，复活 = 重复注入）。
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
    /** 预览要复用真实装配流程，否则配额算不准 */
    private final AssetGateway assetGateway;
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
                AiQualityItem.SOURCE_AUTO_EVAL, AiQualityItem.SOURCE_AUTO_SAMPLE,
                AiQualityItem.SOURCE_AUTO_SUGGESTION,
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
        // `type` 不让人选：它只决定长度上限、默认投递层与埋点分组，
        // 全是**形式**层面的事，与"这条在说什么"无关。由正文长度自动推导。
        // 沿用了旧枚举值（RULE / VARIANT）以免前端返工，但语义已改：
        //   RULE    = 单句（≤200 字）
        //   VARIANT = 整段（>200 字，≤2000 字）
        // 「进哪个语义段」不再由它决定，而是由 `kind` 决定（见 AssetGateway.isDefect）。
        String type = deriveType(text);
        assertTextFitsType(type, text);

        AiQualityItem item = new AiQualityItem();
        item.setDedupKey("item:manual:" + UUID.randomUUID());
        item.setType(type);
        // `kind` 才是语义：人写的默认是 REQUIREMENT（额外要求）；
        // 想表达"平台限制"就传 PROP_TYPE / UNKNOWN_PROP / DATA_BINDING 这类。
        item.setKind(deriveKind(asText(body, "kind")));
        item.setSource(AiQualityItem.SOURCE_MANUAL);
        item.setTitle(defaultTitle(asText(body, "title"), text));
        item.setText(text);
        item.setNote(asText(body, "note"));
        item.setLayers(defaultLayers(body, item.getKind()));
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
        // 手动项创建即生效，但 history 仍要留一条：
        // 否则它后面被停用再复活时，history 会从"retired"开始，
        // 读起来像是"这条从来没有被人启用过"。
        appendHistory(item, "activated", item.getCreatedAt(), username, "手动创建即生效");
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
            // 编辑后长度可能跨过 200 字，type 要跟着重算 ——
            // 否则一条 150 字的项被改到 300 字，还挂在"单句"档却超出上限，自相矛盾
            item.setType(deriveType(text));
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
            item.setLayers(defaultLayers(body, item.getKind()));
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
            // 采纳时经常顺带把正文从"一句话待办"补成完整约束，长度可能跨档
            item.setType(deriveType(text));
            assertTextFitsType(item.getType(), text);
            item.setText(text);
        }

        switch (normalized) {
            case "activate" -> {
                // **采纳即注入的前提**：pending 的项可能还没有可注入正文
                // （例如"提出一条变体"这种待办）。没有正文就没有任何东西能进 prompt，
                // 所以这里必须拦，并要求调用方补 text。
                assertMeaningful(item.getText());
                boolean reviving = AiQualityItem.STATUS_RETIRED.equals(item.getStatus());
                if (reviving && "graduated".equals(item.getRetiredReason())) {
                    // 唯一不允许复活的情况：graduated 是"已经固化进 system.md"。
                    // 复活它会同时走两条通道 —— prompt 文件里一份、动态注入里一份 ——
                    // 而模型会把重复的话当成两条独立要求。
                    throw new IllegalStateException(
                            "该条已固化进系统提示（graduated），再启用会与 system.md 重复注入；"
                                    + "要改行为请改 prompt 文件并发版");
                }
                if (reviving) {
                    // 复活：观测窗口必须重置。
                    // 不重置的话，效果回写会拿"停用之前"的旧基线立刻再判一次，
                    // 一条刚被人工纠正的项可能在第二天又被机器停掉 ——
                    // 那不是纠正，是拉锯。
                    appendHistory(item, "revived", now, username,
                            "复活前状态：" + item.getRetiredReason());
                    item.setRevivedCount(item.getRevivedCount() + 1);
                    item.setLastRevivedAt(now);
                    item.setLastRevivedBy(StringUtils.hasText(username) ? username : "manual");
                    item.setVerdict(AiQualityItem.VERDICT_PENDING);
                    item.setVerdictAt(null);
                    item.setEffectiveStreak(0);
                    item.setEffectSamples(0);
                    item.setBaselineRate(null);
                    item.setEffectRate(null);
                }
                item.setStatus(AiQualityItem.STATUS_ACTIVE);
                item.setActivatedAt(now);
                if (!reviving) {
                    appendHistory(item, "activated", now, username, null);
                }
                item.setRetiredAt(null);
                // retiredReason 已经进了 history，这里必须清空：
                // 留着会让页面同时显示"生效中"和"停用原因"
                item.setRetiredReason(null);
                item.setVersion(item.getVersion() == null ? 1 : item.getVersion() + 1);
            }
            case "retire" -> {
                if (AiQualityItem.STATUS_RETIRED.equals(item.getStatus())) {
                    throw new IllegalStateException("该已停用");
                }
                item.setStatus(AiQualityItem.STATUS_RETIRED);
                item.setRetiredAt(now);
                item.setRetiredReason(StringUtils.hasText(reason) ? reason : "manual");
                appendHistory(item, "retired", now, username, item.getRetiredReason());
            }
            case "ignore" -> {
                if (!AiQualityItem.STATUS_PENDING.equals(item.getStatus())) {
                    throw new IllegalStateException("只有待处理的项可以忽略");
                }
                item.setStatus(AiQualityItem.STATUS_RETIRED);
                item.setRetiredAt(now);
                item.setRetiredReason("ignored");
                appendHistory(item, "ignored", now, username, null);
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

    @Override
    public Map<String, Object> delete(String id, String username) {
        String target = id == null ? "" : id.trim();
        if (!StringUtils.hasText(target)) {
            throw new IllegalArgumentException("id 不能为空");
        }
        AiQualityItem item = repository.findById(target)
                .orElseThrow(() -> new IllegalArgumentException("项不存在: " + target));
        repository.deleteById(target);
        // 删除后必须失效选择缓存：active 项会被注入，缓存不失效会让已删规则继续生效
        selector.invalidate();
        log.info("项已删除 id={} title={} by={}", target, item.getTitle(), username);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", target);
        result.put("deleted", true);
        return result;
    }

    @Override
    public Map<String, Object> deleteBatch(List<String> ids, String username) {
        List<Map<String, Object>> results = new ArrayList<>();
        int succeeded = 0;
        int failed = 0;
        List<String> targets = ids == null ? List.of() : ids;
        for (String id : targets) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            try {
                delete(id, username);
                row.put("ok", true);
                row.put("deleted", true);
                succeeded++;
            } catch (RuntimeException e) {
                // 与 decide-batch 一致：单条失败不整体回滚，逐条返回结果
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
    public Map<String, Object> preview(String layer, String scene, String message,
                                       Object pageSchema, String itemId) {
        AiProperties.Lessons config = properties.getLessons();
        String effectiveLayer = StringUtils.hasText(layer) ? layer.trim() : AiQualityItem.LAYER_ACT;
        String effectiveScene = StringUtils.hasText(scene) ? scene.trim() : defaultScene(effectiveLayer);
        int max = config == null ? 5 : Math.max(1, config.getMaxLessons());
        JsonNode schema = pageSchema == null ? null : aiJson.valueToTree(pageSchema);

        // **走真实的装配流程**（含段内配额与总预算），只是不记注入计数。
        // 早先预览是自己算的：选完就把各条长度加起来，而真装配还有
        // 变体 50% / 规则 83% / 范例 260 字的配额 —— 预览会说"3 条"，实际只进 2 条。
        // 一个会说谎的预览比没有预览更糟：人会按它判断"我这条到底进没进"。
        AssetGateway.Bundle bundle = assetGateway.preview(
                effectiveLayer, effectiveScene, message, schema, null);

        // 用真实的命中 id 反查正文：这样"列出来的"与"模型读到的"是同一批
        Map<String, AiQualityItem> byId = new LinkedHashMap<>();
        for (AiQualityItem item : selector.activeItems()) {
            if (item.getId() != null) {
                byId.put(item.getId(), item);
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String id : bundle.itemIds()) {
            AiQualityItem item = byId.get(id);
            if (item == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.getId());
            row.put("type", item.getType());
            row.put("kind", item.getKind());
            row.put("source", item.getSource());
            row.put("text", item.getText());
            row.put("targetCodes", item.getTargetCodes());
            row.put("injectionCount", item.getInjectionCount());
            rows.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("layer", effectiveLayer);
        result.put("scene", effectiveScene);
        result.put("maxLessons", max);
        result.put("count", rows.size());
        result.put("chars", bundle.chars());
        result.put("lessons", rows);
        // **模型真正会读到的那段原文**（含两处标题行）。
        // 只给条数不给原文时，人没法判断"标题是不是也算进去了""顺序对不对"。
        result.put("block", bundle.block());
        result.put("exemplarIds", bundle.exemplarIds());
        // 只读一次：把「这一条为什么没进」逐闸门回答出来
        if (StringUtils.hasText(itemId)) {
            AiQualityItem target = repository.findById(itemId).orElse(null);
            List<Map<String, Object>> gates = new ArrayList<>();
            for (ItemSelector.Gate gate : selector.explain(
                    target, effectiveLayer, effectiveScene, message, schema)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", gate.name());
                row.put("passed", gate.passed());
                row.put("detail", gate.detail());
                gates.add(row);
            }
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", itemId);
            view.put("injected", bundle.itemIds().contains(itemId));
            view.put("gates", gates);
            result.put("target", view);
        }

        // 冲突检测：同时注入两条互相矛盾的项时，模型会二选一（不可预测），
        // 而页面上两条都显示"生效中"。这里只报告，不阻止 —— 判定一定有误报，
        // 自动阻止会让人学会关掉这个功能。
        List<AiQualityItem> included = new ArrayList<>();
        for (String id : bundle.itemIds()) {
            AiQualityItem item = byId.get(id);
            if (item != null) {
                included.add(item);
            }
        }
        List<Map<String, Object>> conflicts = new ArrayList<>();
        for (ItemConflictDetector.Conflict conflict : ItemConflictDetector.detect(included)) {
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

    /** 生命周期事件最多留几条：够回答"停过几次、谁改的"，又不至于把文档撑大 */
    private static final int MAX_HISTORY = 20;

    /**
     * 追加一条生命周期事件。
     * <p>
     * <b>为什么要有它</b>：项会 启用 → 停用 → 复活 → 再停用。
     * 只看 {@code retiredReason} 单字段的话，每轮都会覆盖上一轮，
     * "这条为什么被停过两次"就永远查不到 —— 而这正是当初禁止复活的唯一理由。
     * 记录留下来，就不必用禁功能来保审计性。
     */
    private static void appendHistory(AiQualityItem item, String event, LocalDateTime at,
                                      String by, String reason) {
        List<Map<String, Object>> history = item.getHistory() == null
                ? new ArrayList<>() : new ArrayList<>(item.getHistory());
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("event", event);
        row.put("at", at == null ? null : at.toString());
        row.put("by", StringUtils.hasText(by) ? by : "manual");
        if (StringUtils.hasText(reason)) {
            row.put("reason", reason);
        }
        history.add(row);
        // 只留最近的：无限增长会让一条老项把文档越撑越大，而没人会翻第 21 条以前的事
        int from = Math.max(0, history.size() - MAX_HISTORY);
        item.setHistory(new ArrayList<>(history.subList(from, history.size())));
    }

    private static String defaultScene(String layer) {
        return switch (layer == null ? "" : layer) {
            case AiQualityItem.LAYER_PLAN -> "page_plan";
            case AiQualityItem.LAYER_REASON -> "agent";
            default -> "page_generate_from_plan";
        };
    }

    /**
     * 由正文长度推导 {@code type}。
     * <p>
     * <b>为什么不让调用方选</b>：{@code type} 只影响三件形式层面的事
     * （长度上限、默认投递层、埋点分组），与"这条在说什么"无关。
     * 让人选等于逼他在"我的规则有 150 字该算哪类"上做无意义的判断，
     * 而选错的后果是它被挂错段落标题（[额外要求] vs [已知缺陷]）。
     * <p>
     * 语义由 {@code kind} 决定，见 {@link com.free.ai.semantic.AssetGateway#isDefect}。
     */
    private static String deriveType(String text) {
        int length = text == null ? 0 : text.length();
        return length > MAX_RULE_CHARS ? AiQualityItem.TYPE_VARIANT : AiQualityItem.TYPE_RULE;
    }

    /** 人写的默认是 REQUIREMENT（额外要求）；传了契约类 kind 就按契约类算 */
    private static String deriveKind(String kind) {
        if (!StringUtils.hasText(kind)) {
            return AiQualityItem.KIND_REQUIREMENT;
        }
        String value = kind.trim().toUpperCase();
        return switch (value) {
            case AiQualityItem.KIND_PROP_TYPE, AiQualityItem.KIND_UNKNOWN_PROP,
                 AiQualityItem.KIND_UNKNOWN_DICT, AiQualityItem.KIND_CHILD_TYPE,
                 AiQualityItem.KIND_SCHEMA_SHAPE, AiQualityItem.KIND_ELEMENT_ID,
                 AiQualityItem.KIND_DATA_BINDING, AiQualityItem.KIND_ACTION -> value;
            default -> AiQualityItem.KIND_REQUIREMENT;
        };
    }

    /** 单句 / 整段上限不同：这不是"多严"，而是"这个词该有多长" */
    private static void assertTextFitsType(String type, String text) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        int max = AiQualityItem.TYPE_VARIANT.equals(type) ? MAX_VARIANT_CHARS : MAX_RULE_CHARS;
        if (text.length() > max) {
            throw new IllegalArgumentException(
                    "正文 " + text.length() + " 字超过上限 " + max
                            + "；请精简到 " + max + " 字以内");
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
     * 默认投递层，按 <b>kind</b> 推导，不按 type。
     * <p>
     * <ul>
     *   <li>契约类（属性 / 字典 / 父子结构 / 数据绑定）→ 只进 act：
     *       规划阶段不写 props，注入了纯属浪费预算；</li>
     *   <li>需求类（额外要求）→ plan + act：组件组合在规划那一步就定死了。</li>
     * </ul>
     * 调用方显式给了就用给的（`layers` 是唯一真源，网关不再按 type 二次拦截）。
     */
    private static List<String> defaultLayers(Map<String, Object> body, String kind) {
        List<String> given = asList(body, "layers");
        if (!given.isEmpty()) {
            return given.stream().filter(AiQualityItem::isKnownLayer).toList();
        }
        boolean defect = AiQualityItem.KIND_PROP_TYPE.equals(kind)
                || AiQualityItem.KIND_UNKNOWN_PROP.equals(kind)
                || AiQualityItem.KIND_UNKNOWN_DICT.equals(kind)
                || AiQualityItem.KIND_CHILD_TYPE.equals(kind)
                || AiQualityItem.KIND_SCHEMA_SHAPE.equals(kind)
                || AiQualityItem.KIND_ELEMENT_ID.equals(kind)
                || AiQualityItem.KIND_DATA_BINDING.equals(kind);
        return defect
                ? List.of(AiQualityItem.LAYER_ACT)
                : List.of(AiQualityItem.LAYER_PLAN, AiQualityItem.LAYER_ACT);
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
        row.put("history", item.getHistory());
        row.put("revivedCount", item.getRevivedCount());
        row.put("lastRevivedAt", item.getLastRevivedAt());
        row.put("lastRevivedBy", item.getLastRevivedBy());
        // 「能不能启用」由后端算好给前端，别让页面自己拼状态规则：
        // 规则一旦有两份实现，迟早出现"按钮可点但接口报 1200"
        row.put("canActivate", canActivate(item));
        row.put("cannotActivateReason", cannotActivateReason(item));
        row.put("version", item.getVersion());
        return row;
    }

    /**
     * 这条现在能不能启用。
     * <p>
     * 三条限制，全部是硬约束而不是偏好：正文不能为空、不能是非法的中间态、
     * 不能是 {@code graduated}（已固化进 system.md，复活会重复注入）。
     */
    private static boolean canActivate(AiQualityItem item) {
        return cannotActivateReason(item) == null;
    }

    private static String cannotActivateReason(AiQualityItem item) {
        if (AiQualityItem.STATUS_ACTIVE.equals(item.getStatus())) {
            return "已在生效中";
        }
        if (AiQualityItem.STATUS_RETIRED.equals(item.getStatus())
                && "graduated".equals(item.getRetiredReason())) {
            return "已固化进系统提示（graduated），启用会与 system.md 重复注入";
        }
        if (!StringUtils.hasText(item.getText())) {
            return "还没有可注入正文，请先补一句";
        }
        return null;
    }
}
