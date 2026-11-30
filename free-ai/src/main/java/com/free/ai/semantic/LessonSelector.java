package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import com.free.ai.repository.AiGenLessonRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 规则选择：从 {@code ai_gen_lessons} 里挑出"这一次该注入哪几条"。
 * <p>
 * 与 {@code AssetGateway} 的分工：这里只回答"选哪些"，网关负责"怎么拼、占多少预算、
 * 与变体怎么去重"。分开是为了让选择逻辑能被单测穷举，而不用构造整个生成链路。
 * <p>
 * <b>为什么每次生成都要选，而不是拼一次常量</b>：不同页面需要不同约束。
 * 把"分页参数写在 Pagination 上"注入到一个纯指标卡页面，除了浪费预算没有别的作用；
 * 更糟的是它会稀释真正相关的那条规则的权重。
 */
@Slf4j
@Component
public class LessonSelector {

    private final AiGenLessonRepository repository;
    private final AiProperties properties;

    /** 规则集缓存：每次生成都读全表太重，但改一条规则不该等几分钟才生效 */
    private volatile Snapshot snapshot;

    public LessonSelector(AiGenLessonRepository repository, AiProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    /**
     * 选出本次要注入的规则。
     *
     * @param layer     {@code act} / {@code plan} / {@code reason}
     * @param scene     当前场景码；{@code reason} 层传 {@code agent}
     * @param message   用户消息，用于关键词闸门
     * @param pageSchema 当前页面（act 层用；为空表示"从空白页生成"，不做组件闸门）
     * @param max       最多返回几条
     */
    public List<AiGenLesson> select(String layer, String scene, String message,
                                    JsonNode pageSchema, int max) {
        AiProperties.Lessons config = properties.getLessons();
        if (config == null || !config.isEnabled() || max <= 0) {
            return List.of();
        }
        List<AiGenLesson> active = activeLessons();
        if (active.isEmpty()) {
            return List.of();
        }
        Set<String> sceneTypes = componentTypes(pageSchema);
        Set<String> seenText = new LinkedHashSet<>();
        List<AiGenLesson> picked = new ArrayList<>();
        for (AiGenLesson lesson : active) {
            if (picked.size() >= max) {
                break;
            }
            if (!appliesTo(lesson, layer, scene)) {
                continue;
            }
            if (!keywordHit(lesson, message)) {
                continue;
            }
            if (!componentHit(lesson, sceneTypes)) {
                continue;
            }
            String normalized = normalize(lesson.getText());
            if (normalized == null || !seenText.add(normalized)) {
                continue;
            }
            picked.add(lesson);
        }
        return picked;
    }

    /**
     * 当前启用的规则，按"越少被注入越靠前"排序。
     * <p>
     * 排序口径说明：计划里写的是"按目标码近 7 天占比降序"，实现改为
     * <b>注入次数升序 + 机械类优先</b>。原因有两个，都不是偷懒：
     * <ol>
     *   <li>占比排序要求每次生成都聚合一遍指标表，成本与收益不匹配；</li>
     *   <li>更重要的是**被验证次数少的规则应该优先拿到样本**。若一直优先注入
     *       "当前错误最多的那条"，新规则永远轮不到足够样本，效果回写也就永远 pending，
     *       淘汰机制等于失效。</li>
     * </ol>
     * 这个偏离写在这里，避免以后有人以为是漏了实现。
     */
    public List<AiGenLesson> activeLessons() {
        AiProperties.Lessons config = properties.getLessons();
        Duration ttl = config == null || config.getCacheTtl() == null
                ? Duration.ofSeconds(30) : config.getCacheTtl();
        Snapshot current = cache();
        if (current != null && current.fresh(ttl)) {
            return current.lessons();
        }
        List<AiGenLesson> loaded;
        try {
            loaded = repository.findByStatusInOrderByCreatedAtDesc(
                    List.of(AiGenLesson.STATUS_ACTIVE));
        } catch (RuntimeException e) {
            // 规则读取失败必须降级为"不注入"，而不是让生成失败：
            // 注入是增强，不是主链路。
            log.warn("读取规则集失败，本次不注入: {}", e.getMessage());
            return current == null ? List.of() : current.lessons();
        }
        List<AiGenLesson> sorted = new ArrayList<>(loaded == null ? List.of() : loaded);
        sorted.sort((left, right) -> {
            boolean leftMechanical = AiGenLesson.TIER_MECHANICAL.equals(left.getTier());
            boolean rightMechanical = AiGenLesson.TIER_MECHANICAL.equals(right.getTier());
            if (leftMechanical != rightMechanical) {
                return leftMechanical ? -1 : 1;
            }
            int byCount = Integer.compare(left.getInjectionCount(), right.getInjectionCount());
            if (byCount != 0) {
                return byCount;
            }
            String leftId = left.getId() == null ? "" : left.getId();
            String rightId = right.getId() == null ? "" : right.getId();
            return leftId.compareTo(rightId);
        });
        snapshot = new Snapshot(List.copyOf(sorted), Instant.now());
        return snapshot.lessons();
    }

    /** 规则集变更后主动失效（激活 / 退役 / 挖取后调用），避免等 TTL */
    public void invalidate() {
        snapshot = null;
    }

    private Snapshot cache() {
        return snapshot;
    }

    /** 场景闸门：{@code appliesTo} 必须包含当前场景 */
    public static boolean appliesTo(AiGenLesson lesson, String layer, String scene) {
        if (lesson.getAppliesTo() == null || lesson.getAppliesTo().isEmpty()) {
            return false;
        }
        if (StringUtils.hasText(scene) && lesson.getAppliesTo().contains(scene)) {
            return true;
        }
        // agent 场景在库里统一记成 "agent"；reason 层只认它
        return AiGenLesson.LAYER_REASON.equals(layer) && lesson.getAppliesTo().contains("agent");
    }

    /** 关键词闸门：非空时必须命中其一 */
    static boolean keywordHit(AiGenLesson lesson, String message) {
        if (lesson.getWhenKeywords() == null || lesson.getWhenKeywords().isEmpty()) {
            return true;
        }
        if (!StringUtils.hasText(message)) {
            return false;
        }
        String haystack = message.toLowerCase(Locale.ROOT);
        for (String keyword : lesson.getWhenKeywords()) {
            if (StringUtils.hasText(keyword) && haystack.contains(keyword.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 组件闸门：规则针对某个组件时，只有页面里真的出现该组件才注入。
     * <p>
     * 空 schema（从空白页生成）不做闸门 —— 那时页面还没生成，类型集合必然为空，
     * 加了闸门就等于"从零生成时永远不注入"，而恰恰是这种场景最需要约束。
     */
    static boolean componentHit(AiGenLesson lesson, Set<String> sceneTypes) {
        if (!StringUtils.hasText(lesson.getComponent()) || "?".equals(lesson.getComponent())) {
            return true;
        }
        return sceneTypes.isEmpty() || sceneTypes.contains(lesson.getComponent());
    }

    /** 页面里出现的组件类型；空页面返回空集 */
    static Set<String> componentTypes(JsonNode schema) {
        Set<String> types = new LinkedHashSet<>();
        if (schema == null || !schema.isObject()) {
            return types;
        }
        JsonNode map = schema.path("elementsMap");
        if (map.isObject()) {
            for (JsonNode element : map) {
                String type = element.path("type").asText("");
                if (!type.isBlank()) {
                    types.add(type);
                }
            }
        }
        collectTypes(schema.path("elements"), types);
        return types;
    }

    private static void collectTypes(JsonNode elements, Set<String> types) {
        if (elements == null || !elements.isArray()) {
            return;
        }
        for (JsonNode element : elements) {
            String type = element.path("type").asText("");
            if (!type.isBlank()) {
                types.add(type);
            }
            collectTypes(element.path("elements"), types);
        }
    }

    /** 去重用的规范化文本：忽略大小写与空白差异 */
    static String normalize(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        return text.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private record Snapshot(List<AiGenLesson> lessons, Instant loadedAt) {
        private boolean fresh(Duration ttl) {
            return loadedAt != null && ttl != null
                    && Instant.now().isBefore(loadedAt.plus(ttl));
        }
    }
}
