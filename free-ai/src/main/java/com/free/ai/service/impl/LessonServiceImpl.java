package com.free.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import com.free.ai.repository.AiGenLessonRepository;
import com.free.ai.semantic.LessonConflictDetector;
import com.free.ai.semantic.LessonSelector;
import com.free.ai.service.LessonMinerService;
import com.free.ai.service.LessonService;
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

/**
 * 规则台账实现。
 * <p>
 * 两条纪律：
 * <ol>
 *   <li><b>正文必须可读</b>。这里的东西会拼进每一次生成；历史上出现过"全 {@code ?}"的
 *       变体被自动采纳后污染所有输出，而指标完全看不出来。所以创建与激活两处都拦一道。</li>
 *   <li><b>状态机不许跳</b>。draft 只能 activate 或 retire；active 只能 retire 或 graduate；
 *       retired 不可复活（要复活应当重新挖一条新的，留下"为什么退役"的记录）。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LessonServiceImpl implements LessonService {

    /** 正文最少可读字符数：太短的话"别写 X"都能被当成规则 */
    private static final int MIN_TEXT_CHARS = 6;

    private final AiGenLessonRepository repository;
    private final LessonMinerService miner;
    private final LessonSelector selector;
    private final AiJson aiJson;
    private final AiProperties properties;

    @Override
    public List<Map<String, Object>> list(String status, String kind) {
        List<AiGenLesson> rows;
        if (StringUtils.hasText(status) && StringUtils.hasText(kind)) {
            rows = repository.findByStatusAndKindOrderByCreatedAtDesc(status, kind);
        } else if (StringUtils.hasText(status)) {
            rows = repository.findByStatusOrderByCreatedAtDesc(status);
        } else if (StringUtils.hasText(kind)) {
            rows = repository.findAllByOrderByCreatedAtDesc().stream()
                    .filter(row -> kind.equals(row.getKind()))
                    .toList();
        } else {
            rows = repository.findAllByOrderByCreatedAtDesc();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (AiGenLesson row : rows) {
            result.add(view(row));
        }
        return result;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> counts = new LinkedHashMap<>();
        for (String status : List.of(AiGenLesson.STATUS_DRAFT, AiGenLesson.STATUS_ACTIVE,
                AiGenLesson.STATUS_RETIRED, AiGenLesson.STATUS_GRADUATED)) {
            counts.put(status, repository.countByStatus(status));
        }
        Map<String, Integer> verdicts = new LinkedHashMap<>();
        for (String verdict : List.of(AiGenLesson.VERDICT_PENDING, AiGenLesson.VERDICT_EFFECTIVE,
                AiGenLesson.VERDICT_NO_EFFECT, AiGenLesson.VERDICT_WORSE,
                AiGenLesson.VERDICT_UNMEASURABLE, AiGenLesson.VERDICT_UNKNOWN)) {
            verdicts.put(verdict, 0);
        }
        for (AiGenLesson row : repository.findByStatusOrderByCreatedAtDesc(AiGenLesson.STATUS_ACTIVE)) {
            String key = StringUtils.hasText(row.getVerdict())
                    ? row.getVerdict() : AiGenLesson.VERDICT_PENDING;
            verdicts.merge(key, 1, Integer::sum);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("counts", counts);
        result.put("verdicts", verdicts);
        result.put("enabled", properties.getLessons() != null && properties.getLessons().isEnabled());
        return result;
    }

    @Override
    public AiGenLesson decide(String id, String action, String text, String username) {
        AiGenLesson lesson = repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("规则不存在: " + id));
        String normalized = action == null ? "" : action.trim();
        if (StringUtils.hasText(text)) {
            assertMeaningful(text);
            lesson.setText(text.trim());
        }
        LocalDateTime now = LocalDateTime.now();
        switch (normalized) {
            case "activate" -> {
                assertMeaningful(lesson.getText());
                if (AiGenLesson.STATUS_RETIRED.equals(lesson.getStatus())
                        || AiGenLesson.STATUS_GRADUATED.equals(lesson.getStatus())) {
                    throw new IllegalStateException("已退役/已固化的规则不能直接启用，请重新挖取一条");
                }
                lesson.setStatus(AiGenLesson.STATUS_ACTIVE);
                lesson.setActivatedAt(now);
                lesson.setVerdict(AiGenLesson.VERDICT_PENDING);
                lesson.setVersion(lesson.getVersion() == null ? 1 : lesson.getVersion() + 1);
            }
            case "retire" -> {
                if (AiGenLesson.STATUS_RETIRED.equals(lesson.getStatus())) {
                    throw new IllegalStateException("该规则已退役");
                }
                lesson.setStatus(AiGenLesson.STATUS_RETIRED);
                lesson.setRetiredAt(now);
                lesson.setRetiredReason("manual");
            }
            case "graduate" -> {
                if (!AiGenLesson.STATUS_ACTIVE.equals(lesson.getStatus())) {
                    throw new IllegalStateException("只有生效中的规则才能标记为已固化");
                }
                lesson.setStatus(AiGenLesson.STATUS_GRADUATED);
                lesson.setRetiredAt(now);
                lesson.setRetiredReason("graduated-to-system-prompt");
            }
            default -> throw new IllegalArgumentException("action 只能是 activate / retire / graduate");
        }
        lesson.setDecidedBy(StringUtils.hasText(username) ? username : "manual");
        repository.save(lesson);
        // 规则集变了必须立刻失效，否则"激活了但不生效"会让人以为是 bug
        selector.invalidate();
        log.info("规则已{} id={} kind={} by={}", normalized, id, lesson.getKind(), lesson.getDecidedBy());
        return lesson;
    }

    @Override
    public Map<String, Object> preview(String layer, String scene, String message, Object pageSchema) {
        AiProperties.Lessons config = properties.getLessons();
        String effectiveLayer = StringUtils.hasText(layer) ? layer.trim() : AiGenLesson.LAYER_ACT;
        String effectiveScene = StringUtils.hasText(scene) ? scene.trim() : defaultScene(effectiveLayer);
        int max = config == null ? 5 : Math.max(1, config.getMaxLessons());
        JsonNode schema = pageSchema == null ? null : aiJson.valueToTree(pageSchema);

        List<AiGenLesson> selected = selector.select(
                effectiveLayer, effectiveScene, message, schema, max);
        List<Map<String, Object>> rows = new ArrayList<>();
        int chars = 0;
        for (AiGenLesson lesson : selected) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", lesson.getId());
            row.put("kind", lesson.getKind());
            row.put("tier", lesson.getTier());
            row.put("text", lesson.getText());
            row.put("targetCodes", lesson.getTargetCodes());
            row.put("injectionCount", lesson.getInjectionCount());
            rows.add(row);
            if (lesson.getText() != null) {
                chars += lesson.getText().length();
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("layer", effectiveLayer);
        result.put("scene", effectiveScene);
        result.put("maxLessons", max);
        result.put("count", rows.size());
        result.put("chars", chars);
        result.put("lessons", rows);
        // 冲突检测：同时注入两条互相矛盾的规则时，模型会二选一（不可预测），
        // 而页面上两条都显示"生效中"。这里只报告，不阻止 —— 判定一定有误报，
        // 自动阻止会让人学会关掉这个功能。
        List<Map<String, Object>> conflicts = new ArrayList<>();
        for (LessonConflictDetector.Conflict conflict : LessonConflictDetector.detect(selected)) {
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
    public Map<String, Object> refresh(int days) {
        Map<String, Object> result = miner.mine(days);
        selector.invalidate();
        return result;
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
                AiGenLesson lesson = decide(id, action, null, username);
                row.put("ok", true);
                row.put("status", lesson.getStatus());
                results.add(row);
                succeeded++;
            } catch (IllegalArgumentException | IllegalStateException e) {
                // 单条失败不影响其余：这是批量操作，不是事务。
                // 整体回滚会让人"点一次全没了"，而失败原因往往只是状态已变。
                row.put("ok", false);
                row.put("message", e.getMessage());
                results.add(row);
                failed++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", targets.size());
        result.put("succeeded", succeeded);
        result.put("failed", failed);
        result.put("results", results);
        return result;
    }

    @Override
    public List<Map<String, Object>> activeForLayer(String layer) {
        String effectiveLayer = StringUtils.hasText(layer) ? layer.trim() : AiGenLesson.LAYER_ACT;
        AiProperties.Lessons config = properties.getLessons();
        int max = config == null ? 5 : Math.max(1, config.getMaxLessons());
        int budget = config == null ? 600 : config.getMaxReasonChars();
        List<Map<String, Object>> rows = new ArrayList<>();
        int chars = 0;
        for (AiGenLesson lesson : selector.activeLessons()) {
            if (rows.size() >= max) {
                break;
            }
            String scene = AiGenLesson.LAYER_REASON.equals(effectiveLayer) ? "agent" : null;
            if (!LessonSelector.appliesTo(lesson, effectiveLayer, scene)) {
                continue;
            }
            String text = lesson.getText() == null ? "" : lesson.getText().trim();
            if (text.isEmpty() || chars + text.length() > budget) {
                continue;
            }
            chars += text.length();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", lesson.getId());
            row.put("text", text);
            rows.add(row);
        }
        return rows;
    }

    private static String defaultScene(String layer) {
        return switch (layer == null ? "" : layer) {
            case AiGenLesson.LAYER_PLAN -> "page_plan";
            case AiGenLesson.LAYER_REASON -> "agent";
            default -> "page_generate_from_plan";
        };
    }

    /**
     * 可读性闸门：至少要有若干个字母/数字/汉字。
     * <p>
     * 只数"非空白字符"是不够的：一串 {@code ?} 或 {@code ***} 长度也够，
     * 但它注入之后模型读到的是一段噪声 —— 历史上这种内容通过过 A/B 并被自动采纳。
     */
    static void assertMeaningful(String text) {
        if (!StringUtils.hasText(text)) {
            throw new IllegalArgumentException("规则正文不能为空");
        }
        int readable = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                readable++;
            }
        }
        if (readable < MIN_TEXT_CHARS) {
            throw new IllegalArgumentException("规则正文没有可读内容（疑似编码损坏），拒绝保存");
        }
    }

    private Map<String, Object> view(AiGenLesson lesson) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", lesson.getId());
        row.put("dedupKey", lesson.getDedupKey());
        row.put("kind", lesson.getKind());
        row.put("tier", lesson.getTier());
        row.put("status", lesson.getStatus());
        row.put("text", lesson.getText());
        row.put("targetCodes", lesson.getTargetCodes());
        row.put("component", lesson.getComponent());
        row.put("propPath", lesson.getPropPath());
        row.put("whenKeywords", lesson.getWhenKeywords());
        row.put("appliesTo", lesson.getAppliesTo());
        row.put("evidence", lesson.getEvidenceJson());
        row.put("evidenceCount", lesson.getEvidenceCount());
        row.put("evidenceDays", lesson.getEvidenceDays());
        row.put("injectionCount", lesson.getInjectionCount());
        row.put("lastInjectedAt", lesson.getLastInjectedAt());
        row.put("baselineRate", lesson.getBaselineRate());
        row.put("effectRate", lesson.getEffectRate());
        row.put("effectSamples", lesson.getEffectSamples());
        // 差值单独给：页面直接显示"+8.2pt"比让人自己算两个数好（与建议队列一致）
        row.put("effectDelta", lesson.getBaselineRate() == null || lesson.getEffectRate() == null
                ? null
                : Math.round((lesson.getEffectRate() - lesson.getBaselineRate()) * 10000d) / 10000d);
        row.put("verdict", lesson.getVerdict());
        row.put("effectNote", lesson.getEffectNote());
        row.put("verdictAt", lesson.getVerdictAt());
        row.put("decidedBy", lesson.getDecidedBy());
        row.put("createdAt", lesson.getCreatedAt());
        row.put("activatedAt", lesson.getActivatedAt());
        row.put("retiredAt", lesson.getRetiredAt());
        row.put("retiredReason", lesson.getRetiredReason());
        row.put("version", lesson.getVersion());
        return row;
    }
}
