package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.knowledge.ExemplarClient;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiGenLesson;
import com.free.ai.model.document.AiGenVariant;
import com.free.ai.service.GenVariantService;
import com.free.ai.service.LessonInjectionCounter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 注入网关：**所有"学到的知识"唯一的注入点**。
 * <p>
 * <b>为什么必须只有一个注入点</b>。这个模块历史上叠过四套机制：组件知识、
 * 范例池、演进变体、改进建议。每一套都说"我影响生成质量"，但实际效果是：
 * <ul>
 *   <li>预算各算各的 —— 规则 1200 字 + 变体 2000 字，叠起来吃掉一次生成的 6%，而这不会报错；</li>
 *   <li>开关只管自己 —— 关掉规则，变体还在注入，于是"关掉之后行为回到基线"这条验收永远不成立；</li>
 *   <li>去重没处做 —— 变体说过的话，规则又说一遍，模型以为那是两条独立要求。</li>
 * </ul>
 * 所以这里把它们收敛成**一次装配、一份预算、一个开关**：
 * 各来源只负责"提供候选"，选谁、拼多少、谁优先，全在这里决定。
 * <p>
 * <b>按证据强度排序</b>，不是按来源新旧：
 * <ol>
 *   <li><b>变体</b>：过了 A/B 双臂，是**因果**证据；</li>
 *   <li><b>规则</b>：有注入组 vs 基线组的大样本对比，是**相关**证据；</li>
 *   <li><b>范例提纲</b>：只是"同类页面长什么样"的结构提示，最弱。</li>
 * </ol>
 * 每一源另有独立上限，防止一个来源把预算吃光（尤其变体是长文本）。
 * <p>
 * <b>与系统提示的边界</b>：这里只产出"用户消息末尾追加的一段文本"，
 * 不碰 {@code system.md} —— 系统提示是版本化静态文件，要可 review、可 diff、可回滚。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetGateway {

    private static final String LESSON_HEADER =
            "[本平台已知缺陷（必须避免；这是历史踩坑记录，不是新的需求）]";
    private static final String VARIANT_HEADER = "[额外要求]";
    private static final String EXEMPLAR_HEADER = "[同类页面的参考结构]";

    /** 变体在总预算里的上限比例：它是人的整段创作，容易吃掉全部预算 */
    private static final double VARIANT_SHARE = 0.5;
    /** 规则的上限比例 */
    private static final double LESSON_SHARE = 0.83;

    private final LessonSelector lessonSelector;
    private final GenVariantService genVariantService;
    private final ExemplarClient exemplarClient;
    private final LessonInjectionCounter injectionCounter;
    private final AiProperties properties;

    /**
     * 一次注入的产物。
     *
     * @param block       拼好的文本块；{@code null} 表示这次什么都不注入（调用方不要追加）
     * @param lessonIds   注入的规则 id（写埋点用，效果回写靠它分组）
     * @param variantIds  注入的变体 id（同样要落库，否则"变体有没有用"只能靠 A/B 那 3 条题）
     * @param exemplarIds 命中的范例 id（{@code markHit} 用）
     * @param hash        内容哈希（写 fingerprint：注入变了，指标就不可直接比）
     * @param chars       文本长度
     */
    public record Bundle(String block, List<String> lessonIds, List<String> variantIds,
                         List<String> exemplarIds, String hash, int chars) {

        public static Bundle empty() {
            return new Bundle(null, List.of(), List.of(), List.of(), null, 0);
        }

        public boolean isEmpty() {
            return !StringUtils.hasText(block);
        }
    }

    /**
     * 组装本次注入。
     *
     * @param layer      {@code act} / {@code plan} / {@code reason}
     * @param scene      场景码；{@code reason} 层传 {@code agent}
     * @param message    用户消息（关键词闸门、范例检索都用它）
     * @param pageSchema 当前页面（组件闸门用）；可为 {@code null}
     * @param moduleId   模块 id（范例按模块召回）；可为 {@code null}
     */
    public Bundle assemble(String layer, String scene, String message,
                           JsonNode pageSchema, Long moduleId) {
        try {
            AiProperties.Lessons config = properties.getLessons();
            if (config == null || !config.isEnabled()) {
                return Bundle.empty();
            }
            int budget = AiGenLesson.LAYER_REASON.equals(layer)
                    ? config.getMaxReasonChars() : config.getMaxInjectChars();

            // ---- 1. 变体（因果证据，优先级最高；reason 层不注入，见下）
            List<Line> variantLines = variantLines(layer);

            // ---- 2. 规则（相关证据）
            List<Line> lessonLines = lessonLines(layer, scene, message, pageSchema,
                    Math.max(1, config.getMaxLessons()), variantLines);

            // ---- 3. 范例提纲（结构提示，只在 act 层）
            List<Line> exemplarLines = exemplarLines(layer, message, moduleId);

            String block = render(budget, variantLines, lessonLines, exemplarLines);
            if (!StringUtils.hasText(block)) {
                return Bundle.empty();
            }
            List<String> lessonIds = idsOf(lessonLines);
            // 只有真正进了 prompt 的才算"注入过"：被预算裁掉的那条不该记，
            // 否则效果回写会把"没注入"当成"注入了但没用"，从而误判为无效。
            injectionCounter.record(lessonIds);
            return new Bundle(block, lessonIds, idsOf(variantLines),
                    idsOf(exemplarLines), Integer.toHexString(block.hashCode()), block.length());
        } catch (RuntimeException e) {
            // 注入永远不能阻塞生成：宁可这次不带任何知识，也不能让用户拿不到页面
            log.warn("注入组装失败，本次不注入: {}", e.getMessage());
            return Bundle.empty();
        }
    }

    // ------------------------------------------------------------------ 各来源

    /**
     * 已采纳的变体。
     * <p>
     * <b>reason 层不注入变体</b>：决策消息只有 256 token 的输出预算，
     * 而一条变体是"页面该怎么写"的整段话，塞进去会挤占决策本身；
     * 而且 ReAct 要的是"选哪个动作"，不是"页面怎么写"。
     */
    private List<Line> variantLines(String layer) {
        if (AiGenLesson.LAYER_REASON.equals(layer)) {
            return List.of();
        }
        AiProperties.Variants variantsConfig = properties.getVariants();
        if (variantsConfig == null || !variantsConfig.isEnabled()) {
            return List.of();
        }
        List<AiGenVariant> adopted;
        try {
            adopted = genVariantService.adoptedVariants();
        } catch (RuntimeException e) {
            log.debug("读取已采纳变体失败，本次不注入: {}", e.getMessage());
            return List.of();
        }
        if (adopted == null || adopted.isEmpty()) {
            return List.of();
        }
        List<Line> lines = new ArrayList<>();
        int max = Math.max(1, variantsConfig.getMaxAdopted());
        for (AiGenVariant variant : adopted) {
            String text = singleLine(variant.getContent());
            if (text == null) {
                continue;
            }
            // 带上 id：注入记录要能回答"这次是哪些变体在起作用"
            lines.add(new Line(variant.getId(), text));
            if (lines.size() >= max) {
                break;
            }
        }
        return lines;
    }

    private List<Line> lessonLines(String layer, String scene, String message,
                                   JsonNode pageSchema, int max, List<Line> variantLines) {
        List<AiGenLesson> lessons = lessonSelector.select(layer, scene, message, pageSchema, max);
        List<Line> lines = new ArrayList<>();
        for (AiGenLesson lesson : lessons) {
            String text = singleLine(lesson.getText());
            if (text == null) {
                continue;
            }
            // 变体已经说过的内容不再重复：变体过了 A/B，优先级更高
            if (containsAny(variantLines, text)) {
                continue;
            }
            lines.add(new Line(lesson.getId(), text));
        }
        return lines;
    }

    private List<Line> exemplarLines(String layer, String message, Long moduleId) {
        if (!AiGenLesson.LAYER_ACT.equals(layer)) {
            return List.of();
        }
        AiProperties.Exemplars config = properties.getExemplars();
        if (config == null || !config.isEnabled() || config.getMax() <= 0) {
            return List.of();
        }
        List<ExemplarClient.Outline> outlines =
                exemplarClient.outlines(message, moduleId, config.getMax());
        List<Line> lines = new ArrayList<>();
        for (ExemplarClient.Outline outline : outlines) {
            String text = singleLine(outline.text());
            if (text != null) {
                lines.add(new Line(outline.id(), text));
            }
        }
        return lines;
    }

    // ------------------------------------------------------------------ 拼装

    /**
     * 按证据强度依次拼装，边拼边扣预算。
     * <p>
     * 超预算的那一条**整条丢弃**，不截半句 —— 截断出来的半句规则会被模型
     * 当成一条完整要求去执行，比不注入更糟。
     * <p>
     * 每段另有一个比例上限：变体是人的整段创作（最长），不给上限就会把
     * 规则和范例全挤掉，而"变体把预算吃光"这件事在指标上完全看不出来。
     */
    private String render(int budget, List<Line> variantLines,
                          List<Line> lessonLines, List<Line> exemplarLines) {
        AiProperties.Exemplars exemplarsConfig = properties.getExemplars();
        StringBuilder block = new StringBuilder();
        int variantCap = (int) (budget * VARIANT_SHARE);
        int lessonCap = (int) (budget * LESSON_SHARE);
        int exemplarCap = exemplarsConfig == null ? 0 : exemplarsConfig.getMaxChars();
        block.append(section(VARIANT_HEADER, variantLines, block.length(),
                budget, variantCap, block.length()));
        block.append(section(LESSON_HEADER, lessonLines, block.length(),
                budget, lessonCap, block.length()));
        block.append(section(EXEMPLAR_HEADER, exemplarLines, block.length(),
                budget, exemplarCap, block.length()));
        return block.toString().trim();
    }

    /**
     * 拼一段。
     * <p>
     * 三个上限同时生效：整块总预算、这一段的配额、以及已经用掉的量。
     * 超预算的行**整条丢弃**（continue 不是 break）：一条超长的不该把后面
     * 更重要的短规则一起挤掉，而顺序是按证据强度排的、与长度无关。
     * <p>
     * 返回的文本里不含任何一条时返回空串 —— 不要留下一个空标题，
     * 那句标题本身也是 token，还会让模型去猜"下面本来要说什么"。
     *
     * @param usedBefore 本段之前已经用掉的字符数
     * @param sectionCap 本段自己的配额（防止一个来源把总预算吃光）
     */
    private String section(String header, List<Line> lines, int sectionStart,
                           int totalBudget, int sectionCap, int usedBefore) {
        if (lines == null || lines.isEmpty() || sectionCap <= 0) {
            return "";
        }
        List<Line> accepted = new ArrayList<>();
        int sectionChars = 0;
        for (Line line : lines) {
            int cost = line.text().length() + 3;
            // 总预算：本段之前 + 标题 + 本段已收 + 这一条
            if (usedBefore + header.length() + 1 + sectionChars + cost > totalBudget) {
                continue;
            }
            if (sectionChars + cost > sectionCap) {
                continue;
            }
            accepted.add(line);
            sectionChars += cost;
        }
        if (accepted.isEmpty()) {
            return "";
        }
        // 只保留真正进来的行：被预算丢掉的那条如果还记进埋点，
        // 效果回写会把它算成"注入过"，于是它的效果永远被低估
        lines.clear();
        lines.addAll(accepted);
        StringBuilder out = new StringBuilder();
        out.append(header).append('\n');
        for (Line line : accepted) {
            out.append("- ").append(line.text()).append('\n');
        }
        out.append('\n');
        return out.toString();
    }

    private static List<String> idsOf(List<Line> lines) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (Line line : lines) {
            if (line.id() != null) {
                ids.add(line.id());
            }
        }
        return List.copyOf(ids);
    }

    private static boolean containsAny(List<Line> haystack, String needle) {
        String normalizedNeedle = normalize(needle);
        if (normalizedNeedle == null) {
            return false;
        }
        for (Line item : haystack) {
            String normalized = normalize(item.text());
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

    /** 一条待注入的行；{@code id} 用于埋点与效果回写，范例没有 id */
    private record Line(String id, String text) {
    }
}
