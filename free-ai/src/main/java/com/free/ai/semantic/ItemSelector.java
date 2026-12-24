package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiQualityItemRepository;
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
 * 从 {@code ai_quality_items} 里挑出「这一次该注入哪几条」。
 * <p>
 * 与 {@link AssetGateway} 的分工：这里只回答"选哪些"，网关负责"怎么拼、占多少预算、
 * 与其它来源怎么去重"。分开是为了让选择逻辑能被单测穷举，不用构造整个生成链路。
 * <p>
 * <b>为什么每次生成都要选，而不是拼一次常量</b>：不同页面需要不同约束。
 * 把"分页参数写在 Pagination 上"注入到一个纯指标卡页面，除了浪费预算没有别的作用；
 * 更糟的是它会稀释真正相关的那条。
 */
@Slf4j
@Component
public class ItemSelector {

    private final AiQualityItemRepository repository;
    private final AiProperties properties;

    /** 规则集缓存：每次生成都读全表太重，但改一条不该等几分钟才生效 */
    private volatile Snapshot snapshot;

    public ItemSelector(AiQualityItemRepository repository, AiProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    /**
     * 选出本次要注入的项。
     *
     * @param layer      {@code act} / {@code plan} / {@code reason}
     * @param scene      当前场景码；{@code reason} 层传 {@code agent}
     * @param message    用户消息，用于关键词闸门
     * @param pageSchema 当前页面（act 层用；为空表示"从空白页生成"，不做组件闸门）
     * @param max        最多返回几条
     */
    public List<AiQualityItem> select(String layer, String scene, String message,
                                      JsonNode pageSchema, int max) {
        AiProperties.Lessons config = properties.getLessons();
        if (config == null || !config.isEnabled() || max <= 0) {
            return List.of();
        }
        List<AiQualityItem> active = activeItems();
        if (active.isEmpty()) {
            return List.of();
        }
        Set<String> sceneTypes = componentTypes(pageSchema);
        Set<String> seenText = new LinkedHashSet<>();
        List<AiQualityItem> candidates = new ArrayList<>();
        for (AiQualityItem item : active) {
            if (!injectsToLayer(item, layer)) {
                continue;
            }
            if (!appliesTo(item, layer, scene)) {
                continue;
            }
            if (!keywordHit(item, message)) {
                continue;
            }
            if (!componentHit(item, sceneTypes)) {
                continue;
            }
            String normalized = normalize(item.getText());
            if (normalized == null || !seenText.add(normalized)) {
                continue;
            }
            candidates.add(item);
        }
        // 通过闸门之后按「与本次需求的相关度」排，而不是只按注入次数轮转：
        // 轮转会塞进一条与需求无关的通用规则，把关键词/组件精准命中的规则挤出预算。
        // 相关度 = 命中的关键词数 + 页面里真的出现了该组件（空 schema 不算组件相关）。
        // 其余次序保持原口径：已验证有效 > 相关度 > 机械可判定 > 注入次数少 > id。
        candidates.sort((left, right) -> {
            boolean leftGood = AiQualityItem.VERDICT_EFFECTIVE.equals(left.getVerdict());
            boolean rightGood = AiQualityItem.VERDICT_EFFECTIVE.equals(right.getVerdict());
            if (leftGood != rightGood) {
                return leftGood ? -1 : 1;
            }
            int byRelevance = Integer.compare(
                    relevance(right, message, sceneTypes), relevance(left, message, sceneTypes));
            if (byRelevance != 0) {
                return byRelevance;
            }
            if (left.autoManaged() != right.autoManaged()) {
                return left.autoManaged() ? -1 : 1;
            }
            int byCount = Integer.compare(left.getInjectionCount(), right.getInjectionCount());
            if (byCount != 0) {
                return byCount;
            }
            String leftId = left.getId() == null ? "" : left.getId();
            String rightId = right.getId() == null ? "" : right.getId();
            return leftId.compareTo(rightId);
        });
        if (candidates.size() > max) {
            return List.copyOf(candidates.subList(0, max));
        }
        return List.copyOf(candidates);
    }

    /** 相关度：命中的关键词个数 + 页面里真的出现该组件（空页面不算） */
    private static int relevance(AiQualityItem item, String message, Set<String> sceneTypes) {
        int score = 0;
        if (item.getWhenKeywords() != null && StringUtils.hasText(message)) {
            String haystack = message.toLowerCase(Locale.ROOT);
            for (String keyword : item.getWhenKeywords()) {
                if (StringUtils.hasText(keyword)
                        && haystack.contains(keyword.toLowerCase(Locale.ROOT))) {
                    score++;
                }
            }
        }
        if (StringUtils.hasText(item.getComponent()) && !"?".equals(item.getComponent())
                && !sceneTypes.isEmpty() && sceneTypes.contains(item.getComponent())) {
            score++;
        }
        return score;
    }

    /**
     * 当前生效的项，排序口径见 {@link #activeItems()}。
     */
    public List<AiQualityItem> activeItems() {
        AiProperties.Lessons config = properties.getLessons();
        Duration ttl = config == null || config.getCacheTtl() == null
                ? Duration.ofSeconds(30) : config.getCacheTtl();
        Snapshot current = snapshot;
        if (current != null && current.fresh(ttl)) {
            return current.items();
        }
        List<AiQualityItem> loaded;
        try {
            loaded = repository.findByStatusOrderByCreatedAtDesc(AiQualityItem.STATUS_ACTIVE);
        } catch (RuntimeException e) {
            // 读取失败必须降级为"不注入"，而不是让生成失败：注入是增强，不是主链路
            log.warn("读取质量项失败，本次不注入: {}", e.getMessage());
            return current == null ? List.of() : current.items();
        }
        List<AiQualityItem> sorted = new ArrayList<>(loaded == null ? List.of() : loaded);
        // 只保留真的能注入的（active 且正文非空）
        sorted.removeIf(item -> !item.injectable());
        sorted.sort((left, right) -> {
            // ① 已验证有效（effective）的优先：否则好规则会被源源不断的新规则挤出预算，
            //    而"被挤出"这件事在指标上完全看不出来
            boolean leftGood = AiQualityItem.VERDICT_EFFECTIVE.equals(left.getVerdict());
            boolean rightGood = AiQualityItem.VERDICT_EFFECTIVE.equals(right.getVerdict());
            if (leftGood != rightGood) {
                return leftGood ? -1 : 1;
            }
            // ② 机械可判定的优先：它们的对错能被契约验证
            boolean leftMechanical = left.autoManaged();
            boolean rightMechanical = right.autoManaged();
            if (leftMechanical != rightMechanical) {
                return leftMechanical ? -1 : 1;
            }
            // ③ 注入次数少的优先：新项才有机会拿到样本，否则效果回写永远 pending，
            //    淘汰机制等于失效
            int byCount = Integer.compare(left.getInjectionCount(), right.getInjectionCount());
            if (byCount != 0) {
                return byCount;
            }
            String leftId = left.getId() == null ? "" : left.getId();
            String rightId = right.getId() == null ? "" : right.getId();
            return leftId.compareTo(rightId);
        });
        snapshot = new Snapshot(List.copyOf(sorted), Instant.now());
        return snapshot.items();
    }

    /** 变更后主动失效（激活 / 退役 / 挖掘后调用），避免等 TTL */
    public void invalidate() {
        snapshot = null;
    }

    /**
     * 回答「这一条为什么没进这次注入」。
     * <p>
     * <b>为什么需要它</b>：项显示"生效中"却没进 prompt 时，页面没有任何解释 ——
     * 用户只能猜。而真正的原因有六种，猜是猜不出来的：
     * 不是 active、层不对、场景不在白名单、关键词没命中、页面里没有那个组件、
     * 或者最后被字符预算挤掉。
     * <p>
     * 逐闸门按**实际注入时的顺序**返回，第一个不通过的就是答案。
     *
     * @return 每条闸门的结果；全部通过时最后一条 {@code name=selected} 为 true
     */
    public List<Gate> explain(AiQualityItem item, String layer, String scene, String message,
                              JsonNode pageSchema) {
        List<Gate> gates = new ArrayList<>();
        if (item == null) {
            gates.add(new Gate("exists", false, "项不存在"));
            return gates;
        }
        boolean active = item.injectable();
        gates.add(new Gate("active", active, active ? "生效中"
                : (AiQualityItem.STATUS_ACTIVE.equals(item.getStatus())
                ? "状态是 active 但没有可注入正文" : "状态是 " + item.getStatus() + "，不参与注入")));

        boolean layerHit = injectsToLayer(item, layer);
        gates.add(new Gate("layer", layerHit, layerHit
                ? "投递层包含 " + layer
                : "投递层是 " + (item.getLayers() == null ? "[]" : item.getLayers())
                + "，不含 " + layer));

        boolean sceneHit = appliesTo(item, layer, scene);
        gates.add(new Gate("scene", sceneHit, sceneHit
                ? "场景白名单包含 " + scene
                : "场景白名单是 " + (item.getAppliesTo() == null ? "[]" : item.getAppliesTo())
                + "，不含 " + scene));

        boolean keywordHit = keywordHit(item, message);
        gates.add(new Gate("keyword", keywordHit, keywordHit
                ? "关键词闸门通过"
                : "需要用户消息命中其一：" + item.getWhenKeywords()));

        Set<String> types = componentTypes(pageSchema);
        boolean componentHit = componentHit(item, types);
        gates.add(new Gate("component", componentHit, componentHit
                ? "组件闸门通过"
                : "这条只对 " + item.getComponent() + " 生效，但当前页面里没有它"));

        // 前五道闸门里只要有一道没过，就不该再声称"前五道都通过" ——
        // 那句话会让人以为问题出在排序上，从而去调 maxLessons 而不是修闸门。
        boolean passedAllGates = active && layerHit && sceneHit && keywordHit && componentHit;
        if (!passedAllGates) {
            String firstFailed = gates.stream()
                    .filter(gate -> !gate.passed())
                    .map(Gate::name)
                    .findFirst().orElse("unknown");
            gates.add(new Gate("selected", false,
                    "前面有闸门没过（最先失败的是 " + firstFailed + "），本次不会注入"));
            return gates;
        }

        boolean selected = select(layer, scene, message, pageSchema, Math.max(1, maxLessons()))
                .stream()
                .anyMatch(candidate -> item.getId() != null
                        && item.getId().equals(candidate.getId()));
        gates.add(new Gate("selected", selected, selected
                ? "本次会注入"
                : "五道闸门都过了，但没排进前 " + maxLessons()
                + " 条（被条数上限或字符预算挤掉）"));
        return gates;
    }

    private int maxLessons() {
        AiProperties.Lessons config = properties.getLessons();
        return config == null ? 5 : config.getMaxLessons();
    }

    /** 一次闸门判定的结果 */
    public record Gate(String name, boolean passed, String detail) {
    }

    // ---------------------------------------------------------------- 闸门

    /**
     * 层闸门：这条项的 {@code layers} 必须包含当前层。
     * <p>
     * 与场景闸门分开是刻意的：场景说的是"哪些场景适用"，层说的是"进哪个 prompt"。
     * 一条需求类规则可能同时进 plan 与 act，但绝不能进 reason（决策只用 256 token）。
     */
    public static boolean injectsToLayer(AiQualityItem item, String layer) {
        if (item.getLayers() == null || item.getLayers().isEmpty()) {
            // 老数据没有 layers：按"只进 act"处理 —— 这是最保守的选择，
            // 进 plan 会改变规划、进 reason 会挤占决策预算
            return AiQualityItem.LAYER_ACT.equals(layer);
        }
        return item.getLayers().contains(layer);
    }

    /** 场景闸门：{@code appliesTo} 必须包含当前场景 */
    public static boolean appliesTo(AiQualityItem item, String layer, String scene) {
        if (item.getAppliesTo() == null || item.getAppliesTo().isEmpty()) {
            return false;
        }
        if (StringUtils.hasText(scene) && item.getAppliesTo().contains(scene)) {
            return true;
        }
        // agent 场景在库里统一记成 "agent"；reason 层只认它
        return AiQualityItem.LAYER_REASON.equals(layer) && item.getAppliesTo().contains("agent");
    }

    /** 关键词闸门：非空时必须命中其一 */
    static boolean keywordHit(AiQualityItem item, String message) {
        if (item.getWhenKeywords() == null || item.getWhenKeywords().isEmpty()) {
            return true;
        }
        if (!StringUtils.hasText(message)) {
            return false;
        }
        String haystack = message.toLowerCase(Locale.ROOT);
        for (String keyword : item.getWhenKeywords()) {
            if (StringUtils.hasText(keyword) && haystack.contains(keyword.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 组件闸门：项针对某个组件时，只有页面里真的出现该组件才注入。
     * <p>
     * 空 schema（从空白页生成）不做闸门 —— 那时页面还没生成，类型集合必然为空，
     * 加了闸门就等于"从零生成时永远不注入"，而恰恰是这种场景最需要约束。
     */
    static boolean componentHit(AiQualityItem item, Set<String> sceneTypes) {
        if (!StringUtils.hasText(item.getComponent()) || "?".equals(item.getComponent())) {
            return true;
        }
        return sceneTypes.isEmpty() || sceneTypes.contains(item.getComponent());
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

    private record Snapshot(List<AiQualityItem> items, Instant loadedAt) {
        private boolean fresh(Duration ttl) {
            return loadedAt != null && ttl != null
                    && Instant.now().isBefore(loadedAt.plus(ttl));
        }
    }
}
