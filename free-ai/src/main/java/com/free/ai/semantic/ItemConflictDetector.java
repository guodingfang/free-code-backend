package com.free.ai.semantic;

import com.free.ai.model.document.AiQualityItem;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 规则冲突检测：找出「两条同时生效、但互相矛盾」的规则。
 * <p>
 * <b>为什么必须有它</b>：注入是按条累加的。两条相反的规则同时进 prompt，
 * 模型会二选一（不可预测），而页面上两条都显示"生效中、效果良好"——
 * 出了问题也定位不到。这类矛盾在人工写规则时必然出现（"用 Tabs 分页" vs "不要用 Tabs"），
 * 而自动挖出来的规则也会：(同一属性) 一条说"必须是 array"、另一条说"必须是 object"。
 * <p>
 * <b>只报告，不阻止</b>：判定一定会有误报（自然语言的"相反"没有可靠算法）。
 * 这里给出的是"值得看一眼"的信号，最终判断留给人 —— 自动阻止会让人学会关掉这个功能。
 */
public final class ItemConflictDetector {

    /** 文本相似度阈值（按字符二元组算 Jaccard）：太低的比较没有意义，只会制造噪音 */
    private static final double SIMILARITY_THRESHOLD = 0.45;

    private ItemConflictDetector() {
    }

    /**
     * 找出这批项里的冲突对。
     *
     * @return 冲突描述（{aId, bId, reason}）；空表示没发现
     */
    public static List<Conflict> detect(List<AiQualityItem> items) {
        List<Conflict> conflicts = new ArrayList<>();
        if (items == null || items.size() < 2) {
            return conflicts;
        }
        for (int i = 0; i < items.size(); i++) {
            for (int j = i + 1; j < items.size(); j++) {
                AiQualityItem left = items.get(i);
                AiQualityItem right = items.get(j);
                String reason = reasonFor(left, right);
                if (reason != null) {
                    conflicts.add(new Conflict(left.getId(), right.getId(), reason));
                }
            }
        }
        return conflicts;
    }

    private static String reasonFor(AiQualityItem left, AiQualityItem right) {
        if (left == null || right == null) {
            return null;
        }
        // 1) 结构冲突：同一个组件的同一个属性，却给了不同要求。
        //    这是最硬的一条 —— 组件契约只能有一个正确答案。
        if (sameTarget(left, right) && !sameText(left.getText(), right.getText())) {
            return "同一条目给出了两种不同要求（" + targetOf(left) + "）";
        }
        // 2) 表述接近但内容不一致：可能互相矛盾（「必须用 X」vs「不要用 X」属于这一类）。
        //    刻意做成"请人工确认"而不是"这就是矛盾" —— 中文的"相反"没有可靠算法，
        //    判错的代价是人对整个提示失去信任，而漏报的代价只是偶尔多看一眼。
        if (differentComponents(left, right)) {
            return null;
        }
        if (!sameText(left.getText(), right.getText())
                && similar(left.getText(), right.getText()) >= SIMILARITY_THRESHOLD) {
            return "两条规则表述接近但内容不一致，可能互相矛盾，请人工确认";
        }
        return null;
    }

    /** 明确指向不同组件时，表述再像也不是同一件事（DataCard.level 与 ChartPro.level 是两回事） */
    private static boolean differentComponents(AiQualityItem left, AiQualityItem right) {
        return StringUtils.hasText(left.getComponent())
                && StringUtils.hasText(right.getComponent())
                && !left.getComponent().equals(right.getComponent());
    }

    private static boolean sameTarget(AiQualityItem left, AiQualityItem right) {
        if (!StringUtils.hasText(left.getComponent()) || !StringUtils.hasText(right.getComponent())) {
            return false;
        }
        if (!left.getComponent().equals(right.getComponent())) {
            return false;
        }
        if (!StringUtils.hasText(left.getPropPath()) || !StringUtils.hasText(right.getPropPath())) {
            return false;
        }
        return left.getPropPath().equals(right.getPropPath());
    }

    private static String targetOf(AiQualityItem lesson) {
        return lesson.getComponent() + " 的 " + lesson.getPropPath();
    }

    private static boolean sameText(String left, String right) {
        String a = normalize(left);
        String b = normalize(right);
        return a != null && a.equals(b);
    }

    /**
     * 字符二元组 Jaccard 相似度。
     * <p>
     * 为什么不用分词：中文分词要引依赖，而这里的用途只是"粗略判断两句话是不是在说同一件事"。
     * 二元组对"同一句约束的两种说法"足够灵敏，也不会把完全无关的句子配成一对。
     */
    static double similar(String left, String right) {
        Set<String> a = bigrams(left);
        Set<String> b = bigrams(right);
        if (a.isEmpty() || b.isEmpty()) {
            return 0d;
        }
        int intersection = 0;
        for (String gram : a) {
            if (b.contains(gram)) {
                intersection++;
            }
        }
        int union = a.size() + b.size() - intersection;
        return union == 0 ? 0d : (double) intersection / union;
    }

    private static Set<String> bigrams(String text) {
        String normalized = normalize(text);
        if (normalized == null || normalized.length() < 2) {
            return Set.of();
        }
        Set<String> grams = new java.util.LinkedHashSet<>();
        for (int i = 0; i + 2 <= normalized.length(); i++) {
            grams.add(normalized.substring(i, i + 2));
        }
        return grams;
    }

    /** 去掉空白与标点，只留字与数字：比较的是"说了什么"，不是格式 */
    private static String normalize(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String cleaned = text.replaceAll("[\\s\\p{Punct}，。；：、！？（）【】《》「」『』…—]", "")
                .toLowerCase(Locale.ROOT);
        return cleaned.isEmpty() ? null : cleaned;
    }

    /** 一条冲突；{@code aId}/{@code bId} 是无序的，前端展示时按稳定性排序即可 */
    public record Conflict(String aId, String bId, String reason) {
    }

    /** 供测试与文档引用：判定所需的相似度阈值 */
    public static double similarityThreshold() {
        return SIMILARITY_THRESHOLD;
    }
}
