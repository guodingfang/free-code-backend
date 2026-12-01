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

    private static final String DEFECT_HEADER =
            "[本平台已知缺陷（必须避免；这是历史踩坑记录，不是新的需求）]";
    private static final String REQUIREMENT_HEADER = "[额外要求]";
    private static final String EXEMPLAR_HEADER = "[同类页面的参考结构]";

    /**
     * 段内配额。
     * <p>
     * 为什么要给两段不同上限：{@code [额外要求]} 是人写的整段创作，容易吃掉全部预算；
     * {@code [已知缺陷]} 是短句清单，可以多用一些。
     */
    private static final double REQUIREMENT_SHARE = 0.5;
    private static final double DEFECT_SHARE = 0.83;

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
        return assemble(layer, scene, message, pageSchema, moduleId, true);
    }

    /**
     * 预览：走**完全相同**的装配流程，但不记注入计数、不产生副作用。
     * <p>
     * <b>为什么必须复用同一套代码</b>：早先预览是自己算的（选完就把各条长度加起来），
     * 而真正的装配还有段内配额与总预算（变体占 50%、规则占 83%、范例 260 字）——
     * 于是预览会说"3 条 166 字"，实际注入可能只进来 2 条。
     * 一个会说谎的预览，比没有预览更糟：人会按它判断"我这条到底进没进"。
     */
    public Bundle preview(String layer, String scene, String message,
                          JsonNode pageSchema, Long moduleId) {
        return assemble(layer, scene, message, pageSchema, moduleId, false);
    }

    private Bundle assemble(String layer, String scene, String message,
                            JsonNode pageSchema, Long moduleId, boolean record) {
        try {
            AiProperties.Lessons config = properties.getLessons();
            if (config == null || !config.isEnabled()) {
                return Bundle.empty();
            }
            int budget = AiQualityItem.LAYER_REASON.equals(layer)
                    ? config.getMaxReasonChars() : config.getMaxInjectChars();

            // 一次选出所有要注入的 item，再按**语义段**分组拼装。
            //
            // ⚠️ 分组依据是 `kind`（这条在说什么），不是 `type`（这条有多长）。
            // 早先按 type 分组，于是"一条 150 字的平台缺陷"被逼成 VARIANT，
            // 注入时挂上 [额外要求] 的标题 —— 模型会把"别碰这个坑"读成"多做这件事"。
            // 长度不该决定语义，`layers` 也不该被 type 二次约束。
            List<AiQualityItem> selected = itemSelector.select(
                    layer, scene, message, pageSchema, Math.max(1, config.getMaxLessons()));

            List<Line> defectLines = new ArrayList<>();
            List<Line> requirementLines = new ArrayList<>();
            for (AiQualityItem item : selected) {
                addLine(isDefect(item) ? defectLines : requirementLines, item);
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

            String block = render(budget, defectLines, requirementLines, exemplarLines);
            if (!StringUtils.hasText(block)) {
                return Bundle.empty();
            }

            List<String> itemIds = new ArrayList<>();
            for (Line line : defectLines) {
                addId(itemIds, line);
            }
            for (Line line : requirementLines) {
                addId(itemIds, line);
            }
            // variantIds = 落在 [额外要求] 段的那些。
            // 埋点里单独留一份，是因为两类证据强度不同、排查时要能分开看；
            // 它现在的口径是"语义段"而不是"type=VARIANT"（两者不再等价）。
            List<String> variantIds = new ArrayList<>();
            for (Line line : requirementLines) {
                addId(variantIds, line);
            }
            // 只有真正进了 prompt 的才算"注入过"：被预算裁掉的那条不该记，
            // 否则效果回写会把"没注入"当成"注入了但没用"，从而误判为无效。
            // 预览模式不记 —— 否则人点几次预览就能把一条项的注入次数刷上去，
            // 效果回写的分母会被人为放大。
            if (record) {
                injectionCounter.record(itemIds);
            }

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

    /**
     * 这条属于「平台已知缺陷」还是「额外要求」。
     * <p>
     * <b>判据是 {@code kind}，不是长度、也不是 {@code type}。</b>
     * 契约类（属性类型 / 不存在的属性 / 字典 / 父子结构 / 数据绑定）讲的是
     * "平台有这样的限制，别去碰"；其余讲的是"这次要多做点什么"。
     * <p>
     * 早先按 {@code type} 分（RULE→缺陷 / VARIANT→要求），看似等价 ——
     * 因为机器挖的都是 RULE、人写的长文都是 VARIANT。但那是**巧合**：
     * 一条 150 字的平台缺陷被长度上限逼成 VARIANT，就被挂上了「额外要求」标题，
     * 模型会把"别碰这个坑"读成"多做这件事"。
     */
    public static boolean isDefect(AiQualityItem item) {
        String kind = item.getKind();
        if (kind == null) {
            // 没有 kind 的老数据：按来源兜底 —— 机器挖的自带契约语义
            return AiQualityItem.SOURCE_AUTO_METRIC.equals(item.getSource());
        }
        return switch (kind) {
            case AiQualityItem.KIND_PROP_TYPE, AiQualityItem.KIND_UNKNOWN_PROP,
                 AiQualityItem.KIND_UNKNOWN_DICT, AiQualityItem.KIND_CHILD_TYPE,
                 AiQualityItem.KIND_SCHEMA_SHAPE, AiQualityItem.KIND_ELEMENT_ID,
                 AiQualityItem.KIND_DATA_BINDING -> true;
            default -> false;
        };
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
    private String render(int budget, List<Line> defectLines,
                          List<Line> requirementLines, List<Line> exemplarLines) {
        AiProperties.Exemplars exemplarsConfig = properties.getExemplars();
        StringBuilder block = new StringBuilder();
        int defectCap = (int) (budget * DEFECT_SHARE);
        int requirementCap = (int) (budget * REQUIREMENT_SHARE);
        int exemplarCap = exemplarsConfig == null ? 0 : exemplarsConfig.getMaxChars();
        // 缺陷段在前：它更短、更硬（"别碰这个坑"），且被裁掉的代价更大
        block.append(section(DEFECT_HEADER, defectLines, block.length(), budget, defectCap));
        block.append(section(REQUIREMENT_HEADER, requirementLines, block.length(),
                budget, requirementCap));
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
