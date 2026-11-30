package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 注入网关：把「学到的规则」和「已采纳的变体」合成一段可以拼进 prompt 的文本。
 * <p>
 * <b>为什么需要一层网关，而不是各处自己拼</b>：
 * <ul>
 *   <li><b>预算只能算一次</b>。三层各有各的字符上限，如果调用方各拼各的，
 *       "规则 1200 字 + 变体 2000 字"叠起来就把一次生成的上下文吃掉一大块，
 *       而这件事不会报错，只会让模型变笨 —— 那是最难查的一类退化。</li>
 *   <li><b>互斥去重只能在一处做</b>。变体是人工写的整段话，规则是机器挖的单句，
 *       两者很容易表达同一件事。重复注入会让模型以为那是"两条独立要求"。</li>
 *   <li><b>降级必须统一</b>。任何一步失败都返回空块，绝不能让生成失败。
 *       注入是增强，不是主链路。</li>
 * </ul>
 * <p>
 * <b>与系统提示的边界</b>：这里只产出「用户消息末尾追加的一段文本」，
 * 不碰 {@code system.md} —— 系统提示是版本化静态文件，要可 review、可 diff、可回滚。
 * 动态内容混进去之后，"这一版 prompt 到底长什么样"就再也说不清了。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetGateway {

    private static final String LESSON_HEADER =
            "[本平台已知缺陷（必须避免；这是历史踩坑记录，不是新的需求）]";

    private final LessonSelector lessonSelector;
    private final AiProperties properties;

    /**
     * 一次注入的产物。
     *
     * @param block      拼好的文本块；{@code null} 表示这次什么都不注入（调用方不要追加）
     * @param lessonIds  实际注入的规则 id（写埋点用，效果回写靠它分组）
     * @param hash       内容哈希（写 fingerprint 用：注入变了，指标就不可直接比）
     * @param chars      文本长度（排查"这次为什么生成变慢了"用）
     */
    public record Bundle(String block, List<String> lessonIds, String hash, int chars) {

        public static Bundle empty() {
            return new Bundle(null, List.of(), null, 0);
        }

        public boolean isEmpty() {
            return !StringUtils.hasText(block);
        }
    }

    /**
     * 组装本次注入。
     *
     * @param layer       {@code act} / {@code plan} / {@code reason}
     * @param scene       场景码；{@code reason} 层传 {@code agent}
     * @param message     用户消息（关键词闸门用）
     * @param pageSchema  当前页面（组件闸门用）；可为 {@code null}
     * @param variants    已采纳的变体正文，<b>只用于互斥去重，不在这里拼装</b> ——
     *                    变体由 {@code GenVariantInjector} 负责，同一份内容只拼一次，
     *                    否则模型会看到两段一模一样的"额外要求"
     */
    public Bundle assemble(String layer, String scene, String message,
                           JsonNode pageSchema, List<String> variants) {
        try {
            AiProperties.Lessons config = properties.getLessons();
            if (config == null || !config.isEnabled()) {
                return Bundle.empty();
            }
            List<AiGenLesson> lessons = lessonSelector.select(
                    layer, scene, message, pageSchema, Math.max(1, config.getMaxLessons()));
            List<String> variantLines = variants == null ? List.of() : variants;

            List<AiGenLesson> candidates = new ArrayList<>();
            List<String> candidateLines = new ArrayList<>();
            for (AiGenLesson lesson : lessons) {
                String text = singleLine(lesson.getText());
                if (text == null) {
                    continue;
                }
                // 变体已经说过的内容不再重复：变体过了 A/B，优先级更高
                if (containsAny(variantLines, text)) {
                    continue;
                }
                candidates.add(lesson);
                candidateLines.add(text);
            }

            int maxChars = AiGenLesson.LAYER_REASON.equals(layer)
                    ? config.getMaxReasonChars() : config.getMaxInjectChars();
            // 预算与 id 必须一起算：早期实现先把 id 攒齐再截预算，
            // 结果"被预算丢掉的那条"仍然记进了 lessonIds ——
            // 效果回写会把它算成"注入过"，于是它的效果永远被低估。
            int consumed = LESSON_HEADER.length() + 1;
            List<String> accepted = new ArrayList<>();
            List<String> lessonIds = new ArrayList<>();
            for (int i = 0; i < candidates.size(); i++) {
                String line = candidateLines.get(i);
                int cost = line.length() + 3;
                if (consumed + cost > maxChars) {
                    // continue 而不是 break：一条超长规则不该把后面更重要的短规则一起挤掉。
                    continue;
                }
                accepted.add(line);
                consumed += cost;
                String id = candidates.get(i).getId();
                if (id != null) {
                    lessonIds.add(id);
                }
            }
            if (accepted.isEmpty()) {
                return Bundle.empty();
            }
            StringBuilder block = new StringBuilder();
            block.append(LESSON_HEADER).append('\n');
            for (String line : accepted) {
                block.append("- ").append(line).append('\n');
            }

            String text = block.toString().trim();
            return new Bundle(text, List.copyOf(lessonIds),
                    Integer.toHexString(text.hashCode()), text.length());
        } catch (RuntimeException e) {
            // 注入永远不能阻塞生成：宁可这次不带规则，也不能让用户拿不到页面
            log.warn("规则/变体注入组装失败，本次不注入: {}", e.getMessage());
            return Bundle.empty();
        }
    }

    /**
     * 单条规则超预算就整条丢弃而不是截断半句 ——
     * 截断出来的半句规则会被模型当成一条完整要求去执行，比不注入更糟。
     * （预算计算已内联进 {@link #assemble}：它必须与 lessonIds 同步推进，
     * 否则"被丢弃的那条"仍会记进埋点，效果回写就会把它算成注入过。）
     */

    private static boolean containsAny(List<String> haystack, String needle) {
        String normalizedNeedle = normalize(needle);
        if (normalizedNeedle == null) {
            return false;
        }
        for (String item : haystack) {
            String normalized = normalize(item);
            if (normalized == null) {
                continue;
            }
            if (normalized.contains(normalizedNeedle) || normalizedNeedle.contains(normalized)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        return text.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    /** 单行化：规则正文里出现换行会让它读起来像"一段新 prompt"而不是"一句约束" */
    private static String singleLine(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String single = text.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return single.isEmpty() ? null : single;
    }
}
