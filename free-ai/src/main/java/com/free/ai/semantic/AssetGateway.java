package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.client.knowledge.ExemplarClient;
import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.service.ItemInjectionCounter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 注入网关：**所有会被拼进生成 prompt 的内容，唯一的出口**。
 * <p>
 * <b>为什么必须只有一个出口</b>。这块历史上叠过四套机制：组件知识、范例池、
 * 演进变体、改进建议。每一套都说"我影响生成质量"，但实际效果是：
 * <ul>
 *   <li>预算各算各的 —— 规则 1200 字 + 变体 2000 字，叠起来吃掉一次生成的 6%，而这不会报错；</li>
 *   <li>开关只管自己 —— 关掉规则，变体还在注入，于是"关掉之后行为回到基线"这条验收永远不成立；</li>
 *   <li>去重没处做 —— 变体说过的话，规则又说一遍，模型以为那是两条独立要求。</li>
 * </ul>
 * 所以这里把它们收敛成**一次装配、一份预算、一个开关**。
 *
 * <h3>三个来源，按证据强度排序</h3>
 * <ol>
 *   <li><b>VARIANT</b>（{@code type=VARIANT} 的 item）：人写的整段指令，人看过才采纳；</li>
 *   <li><b>RULE</b>（{@code type=RULE} 的 item）：单句约束，有注入组 vs 基线组的大样本对比；</li>
 *   <li><b>范例提纲</b>：只是"同类页面长什么样"的结构提示，最弱。</li>
 * </ol>
 * 每一源另有段内配额，防止一个来源把预算吃光（尤其变体是长文本）。
 *
 * <h3>分层投递</h3>
 * <table>
 *   <tr><td>plan</td><td>VARIANT + RULE（组件组合在 plan 就定死）</td></tr>
 *   <tr><td>act</td><td>VARIANT + RULE + 范例提纲</td></tr>
 *   <tr><td>reason</td><td>只 RULE（决策只输出 256 token，长文本会挤爆）</td></tr>
 * </table>
 *
 * <p>
 * <b>与系统提示的边界</b>：这里只产出"用户消息末尾追加的一段文本"，
 * 不碰 {@code system.md} —— 系统提示是版本化静态文件，要可 review、可 diff、可回滚。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetGateway {

    private static final String VARIANT_HEADER = "[额外要求]";
    private static final String LESSON_HEADER =
            "[本平台已知缺陷（必须避免；这是历史踩坑记录，不是新的需求）]";
    private static final String EXEMPLAR_HEADER = "[同类页面的参考结构]";

    /** 变体在总预算里的上限比例：它是人的整段创作，容易吃掉全部预算 */
    private static final double VARIANT_SHARE = 0.5;
    /** 规则的上限比例（留给范例一点空间） */
    private static final double LESSON_SHARE = 0.83;

    private final ItemSelector itemSelector;
    private final ExemplarClient exemplarClient;
    private final ItemInjectionCounter injectionCounter;
    private final AiProperties properties;

    /**
     * 一次注入的产物。
     *
     * @param block       拼好的文本块；{@code null} 表示这次什么都不注入（调用方不要追加）
     * @param itemIds     注入的 item id（含 RULE 与 VARIANT）—— 写埋点，效果回写靠它分组
     * @param variantIds  {@code itemIds} 里 {@code type=VARIANT} 的那部分
     *                    （单独给一份：两类证据强度不同，排查时要能分开看）
     * @param exemplarIds 命中的范例 id（{@code markHit} 用）
     * @param hash        内容哈希（写 fingerprint：注入变了，指标就不可直接比）
     * @param chars       文本长度
     */
    public record Bundle(String block, List<String> itemIds, List<String> variantIds,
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
            int budget = AiQualityItem.LAYER_REASON.equals(layer)
                    ? config.getMaxReasonChars() : config.getMaxInjectChars();

            // 一次选出所有要注入的 item（RULE 与 VARIANT 混在一起），再按类型分组拼装
            List<AiQualityItem> selected = itemSelector.select(
                    layer, scene, message, pageSchema, Math.max(1, config.getMaxLessons()));

            List<Line> variantLines = new ArrayList<>();
            List<Line> ruleLines = new ArrayList<>();
            for (AiQualityItem item : selected) {
                // reason 层不收 VARIANT：一段变体会把 256 token 的决策输出挤掉
                if (AiQualityItem.TYPE_VARIANT.equals(item.getType())
                        && !AiQualityItem.LAYER_REASON.equals(layer)) {
                    addLine(variantLines, item);
                } else if (!AiQualityItem.TYPE_VARIANT.equals(item.getType())) {
                    addLine(ruleLines, item);
                }
            }

            // 范例提纲只在 act 层：它给的是"页面长什么样"，规划阶段还没有元素
            List<ExemplarClient.Outline> outlineList = AiQualityItem.LAYER_ACT.equals(layer)
                    ? exemplarOutlines(message, moduleId) : List.of();
            List<Line> exemplarLines = new ArrayList<>();
            for (ExemplarClient.Outline outline : outlineList) {
                String text = singleLine(outline.text());
                if (text != null) {
                    exemplarLines.add(new Line(outline.id(), text));
                }
            }

            String block = render(budget, variantLines, ruleLines, exemplarLines);
            if (!StringUtils.hasText(block)) {
                return Bundle.empty();
            }

            List<String> itemIds = new ArrayList<>();
            for (Line line : variantLines) {
                addId(itemIds, line);
            }
            for (Line line : ruleLines) {
                addId(itemIds, line);
            }
            List<String> variantIds = new ArrayList<>();
            for (Line line : variantLines) {
                addId(variantIds, line);
            }
            // 只有真正进了 prompt 的才算"注入过"：被预算裁掉的那条不该记，
            // 否则效果回写会把"没注入"当成"注入了但没用"，从而误判为无效。
            injectionCounter.record(itemIds);

            return new Bundle(block, List.copyOf(itemIds), List.copyOf(variantIds),
                    idsOf(exemplarLines), Integer.toHexString(block.hashCode()), block.length());
        } catch (RuntimeException e) {
            // 注入永远不能阻塞生成：宁可这次不带任何知识，也不能让用户拿不到页面
            log.warn("注入组装失败，本次不注入: {}", e.getMessage());
            return Bundle.empty();
        }
    }

    private static void addLine(List<Line> lines, AiQualityItem item) {
        String text = singleLine(item.getText());
        if (text != null) {
            lines.add(new Line(item.getId(), text));
        }
    }

    private static void addId(List<String> ids, Line line) {
        if (line.id() != null) {
            ids.add(line.id());
        }
    }

    private List<ExemplarClient.Outline> exemplarOutlines(String message, Long moduleId) {
        AiProperties.Exemplars config = properties.getExemplars();
        if (config == null || !config.isEnabled() || config.getMax() <= 0) {
            return List.of();
        }
        try {
            List<ExemplarClient.Outline> outlines =
                    exemplarClient.outlines(message, moduleId, config.getMax());
            return outlines == null ? List.of() : outlines;
        } catch (RuntimeException e) {
            log.debug("范例检索失败，本次不带范例: {}", e.getMessage());
            return List.of();
        }
    }

    // ------------------------------------------------------------------ 拼装

    /**
     * 按证据强度依次拼装，边拼边扣预算。
     * <p>
     * 三个上限同时生效：整块总预算、每一段的配额、以及已经用掉的量。
     * 超预算的行**整条丢弃**（continue 不是 break）：一条超长的不该把后面
     * 更重要的短规则一起挤掉，而顺序是按证据强度排的、与长度无关。
     */
    private String render(int budget, List<Line> variantLines,
                          List<Line> ruleLines, List<Line> exemplarLines) {
        AiProperties.Exemplars exemplarsConfig = properties.getExemplars();
        StringBuilder block = new StringBuilder();
        int variantCap = (int) (budget * VARIANT_SHARE);
        int ruleCap = (int) (budget * LESSON_SHARE);
        int exemplarCap = exemplarsConfig == null ? 0 : exemplarsConfig.getMaxChars();
        block.append(section(VARIANT_HEADER, variantLines, block.length(), budget, variantCap));
        block.append(section(LESSON_HEADER, ruleLines, block.length(), budget, ruleCap));
        block.append(section(EXEMPLAR_HEADER, exemplarLines, block.length(), budget, exemplarCap));
        return block.toString().trim();
    }

    /**
     * 拼一段。返回的文本里不含任何一条时返回空串 ——
     * 不要留下一个空标题：那句标题本身也是 token，还会让模型去猜"下面本来要说什么"。
     *
     * @param usedBefore 本段之前已经用掉的字符数
     * @param sectionCap 本段自己的配额（防止一个来源把总预算吃光）
     */
    private String section(String header, List<Line> lines, int usedBefore,
                           int totalBudget, int sectionCap) {
        if (lines == null || lines.isEmpty() || sectionCap <= 0) {
            return "";
        }
        List<Line> accepted = new ArrayList<>();
        int sectionChars = 0;
        for (Line line : lines) {
            int cost = line.text().length() + 3;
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

    /** 单行化：正文里出现换行会让它读起来像"一段新 prompt"而不是"一句约束" */
    private static String singleLine(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String single = text.replace('\r', ' ').replace('\n', ' ')
                .replaceAll("\\s+", " ").trim();
        return single.isEmpty() ? null : single;
    }

    /** 一条待注入的行；{@code id} 用于埋点与效果回写，范例带自己的 id */
    private record Line(String id, String text) {
    }
}
