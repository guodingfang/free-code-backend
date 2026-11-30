package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 学到的规则：一条「可以注入到生成 prompt」的短指令。
 * <p>
 * <b>为什么要有这张表</b>：在它之前，系统的"学习"只发生在两处 ——
 * 组件语义（人写）、演进变体（人写 + 3 条题 A/B）。两者都不是"从失败里自动长出来的"。
 * 于是「发现错误 → 改进 → 验证 → 固化」这条链里，只有"发现"和"固化"通了，
 * 中间"改进"始终要靠人从头写。
 * <p>
 * <b>与变体的分工</b>（两者都存在，不要合并）：
 * <ul>
 *   <li>变体：人写整段，A/B 只跑 {@code abCaseCount} 条题，用来验证"一大段话有没有用"；</li>
 *   <li>规则：机器挖单条，按"注入组 vs 未注入组"的大样本对比度量，用来回答"这一句话有没有用"。</li>
 * </ul>
 * 注入时两者互斥去重，不会重复。
 * <p>
 * <b>为什么正文必须模板化/人写</b>：这里的东西会被拼进**每一次**生成。
 * 让 LLM 自由撰写候选，一旦写错就是"所有页面都更容易错"，而看板看不出来
 * （历史上全 {@code ?} 的变体就这样通过 A/B 被自动采纳过）。
 */
@Data
@Document(collection = "ai_gen_lessons")
public class AiGenLesson {

    // ---------------------------------------------------------------- kind

    /** props 类型不符：期望值可从组件契约精确导出，所以可以自动学 */
    public static final String KIND_PROP_TYPE = "PROP_TYPE";
    /** props 写了契约里没有的键：同上 */
    public static final String KIND_UNKNOWN_PROP = "UNKNOWN_PROP";
    /** 引用了不存在的字典类型：平台真相可查 */
    public static final String KIND_UNKNOWN_DICT = "UNKNOWN_DICT";
    /** 子元素放错父级（如 TabPanelPage 摊平到 PageContainer） */
    public static final String KIND_CHILD_TYPE = "CHILD_TYPE";
    /** schema 形状不合法 */
    public static final String KIND_SCHEMA_SHAPE = "SCHEMA_SHAPE";
    /** 元素 id 重复/缺失 */
    public static final String KIND_ELEMENT_ID = "ELEMENT_ID";
    /** 有数据组件却没有绑定来源 */
    public static final String KIND_DATA_BINDING = "DATA_BINDING";
    /** 需求类：组件取舍、结构约定（只能人来判断） */
    public static final String KIND_REQUIREMENT = "REQUIREMENT";
    /** 评测失败断言 */
    public static final String KIND_EVAL_CHECK = "EVAL_CHECK";
    /** ReAct 动作选择（agent 侧） */
    public static final String KIND_ACTION = "ACTION";

    // ---------------------------------------------------------------- tier

    /** 可机器判定对错：证据够就自动启用 */
    public static final String TIER_MECHANICAL = "mechanical";
    /** 需要人判断：一律停在 draft */
    public static final String TIER_JUDGMENT = "judgment";

    // ---------------------------------------------------------------- status

    public static final String STATUS_DRAFT = "draft";
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_RETIRED = "retired";
    /** 已固化进 system.md，不再注入（自我清理，避免规则越积越多） */
    public static final String STATUS_GRADUATED = "graduated";

    // ---------------------------------------------------------------- verdict

    public static final String VERDICT_PENDING = "pending";
    public static final String VERDICT_EFFECTIVE = "effective";
    public static final String VERDICT_NO_EFFECT = "no_effect";
    public static final String VERDICT_WORSE = "worse";
    public static final String VERDICT_UNKNOWN = "unknown";

    // ---------------------------------------------------------------- layer

    /** 注入到页面生成 / 修改 / 修复的 prompt */
    public static final String LAYER_ACT = "act";
    /** 注入到规划（page_plan）的 prompt：决定组件组合与数据绑定 */
    public static final String LAYER_PLAN = "plan";
    /** 注入到 Agent 的 ReAct 决策消息 */
    public static final String LAYER_REASON = "reason";

    @Id
    private String id;

    /**
     * 去重键：同 kind + 同组件 + 同属性只应有一条。
     * <p>
     * 没有它，每跑一次挖取就会重复插入同样的规则，队列立刻变成噪音，
     * 而人去重 100 条规则的成本远高于写一条。
     */
    @Indexed(unique = true)
    private String dedupKey;

    /** 见 {@code KIND_*} */
    @Indexed
    private String kind;

    /** see {@code TIER_*} */
    private String tier;

    /** see {@code STATUS_*} */
    @Indexed
    private String status;

    /**
     * 注入正文：单行、≤120 字、必须可读。
     * <p>
     * 只允许一行是刻意的：多行会变成"一段新 prompt"，而规则应该是"一句约束"。
     * 长度上限则由预算倒推 —— 5 条 × 120 字 ≈ 600 token，占一次生成的 3% 以内。
     */
    private String text;

    /** 目标错误码：效果回写按它算"注入组的该错误发生率" */
    private List<String> targetCodes;

    /** 组件类型（如 {@code ChartPro}）；可空 */
    private String component;

    /** 属性路径（如 {@code config.props.grids}）；可空 */
    private String propPath;

    /**
     * 相关性关键词：非空时必须命中用户消息之一才会注入。
     * <p>
     * 空列表 = 总是候选。用于"分页类规则不要注入到纯 KPI 页"这类场景，
     * 避免无关规则挤占预算。
     */
    private List<String> whenKeywords;

    /**
     * 场景白名单，决定这条规则投递到哪一层。
     * <p>
     * 取值为 {@code page_generate} / {@code page_modify} / {@code page_generate_from_plan} /
     * {@code page_repair} / {@code page_plan} / {@code agent}。
     */
    private List<String> appliesTo;

    /** 证据：{count, days, firstSeen, lastSeen, samples[]} */
    private Map<String, Object> evidenceJson;

    private int evidenceCount;

    private int evidenceDays;

    /** 被注入过多少次：效果回写要按样本量决定是否给结论 */
    private int injectionCount;

    private LocalDateTime lastInjectedAt;

    /** 激活时该维度/该错误码的基线发生率 */
    private Double baselineRate;

    /** 回写时同口径的实测发生率 */
    private Double effectRate;

    private int effectSamples;

    private String verdict;

    private LocalDateTime verdictAt;

    private String decidedBy;

    private LocalDateTime createdAt;

    private LocalDateTime activatedAt;

    private LocalDateTime retiredAt;

    private String retiredReason;

    /** 规则集版本：内容变化时递增，用来解释"同一批规则为什么效果变了" */
    private Integer version;
}
