package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 质量改进项：**唯一一张**「会被注入到生成 prompt 里的东西」。
 * <p>
 * <b>为什么合并成一张表</b>。此前有五套机制并存：
 * 规则台账（{@code ai_gen_lessons}）、演进变体（{@code ai_gen_variants}）、
 * 改进建议（{@code ai_quality_suggestions}）、范例池、组件观测。
 * 每套有自己的状态值、自己的生命周期、自己的验证方式，结果是：
 * <ul>
 *   <li>用户要先想"这是规则还是变体还是建议"，而不是"这条现在生效吗"；</li>
 *   <li>预算各算各的 —— 规则 1200 字 + 变体 2000 字叠起来吃掉 6% 上下文，**且不报错**；</li>
 *   <li>开关只管自己 —— 关掉规则，变体还在注入，于是"关掉回到基线"这条验收永远不成立。</li>
 * </ul>
 * 合并后：<b>一张表、三态、四来源、三类型</b>。
 *
 * <h3>三态</h3>
 * <pre>
 * pending  →  active  ⇄  retired
 * </pre>
 * 只有这三态。变体原本多一个 {@code testing}（生效但 A/B 验证中），
 * A/B 已移除（判不出来：11 条题时 1 条 = 9pt，而同题三轮会 4/11、9/11、7/11 波动），
 * 所以那个状态不再有意义 —— 变体的"验证"就是人看。
 * <p>
 * <b>{@code retired} 可以复活</b>（唯一例外是 {@code graduated}，见
 * {@code ItemServiceImpl.decide}）。一开始我把复活禁掉了，理由是"要留下为什么退役的记录"，
 * 但这理由站不住脚，两个反例：
 * <ul>
 *   <li><b>机器判错时人无法纠正</b>：{@code effect-regression} 是按 30 个样本的
 *       相关性自动停用的，完全可能是噪声或一次上游抖动。人认为是误判，却没有入口改回来 ——
 *       这违背了"最终由人决定"这条最基本的分工。</li>
 *   <li><b>"重新挖取"根本不复活</b>：{@code dedupKey} 是稳定的
 *       （{@code item:metric:PROP_TYPE|ChartPro|…}），挖掘器再次命中同一条时
 *       只刷新证据、不动 {@code status}。所以原来那句"请重新挖取或新建一条"
 *       对自动项是错的指引；而"新建一条"会造出 dedupKey 不同、正文相同的重复项。</li>
 * </ul>
 * 正确做法是：允许复活，但**重置观测窗口**（否则旧基线会让它立刻被再判一次"变差"），
 * 并把每次停用/复活写进 {@link #history}。审计性靠记录保证，不靠禁功能保证。
 *
 * <h3>四来源</h3>
 * {@code auto-metric}（线上签名挖的）/ {@code auto-eval}（评测失败挖的）/
 * {@code auto-suggestion}（从建议采纳转来的）/ {@code manual}（人手写）。
 * <p>
 * 来源决定两件事：能否**自动启用**（只有 {@code auto-metric} 的机械类可以），
 * 能否**自动退役**（只有它）。
 *
 * <h3>三类型</h3>
 * {@code RULE}（单句约束 ≤120 字）/ {@code VARIANT}（整段指令 ≤2000 字）/
 * {@code EXEMPLAR}（结构提纲，由范例池命中，不落库成 item —— 见
 * {@link #TYPE_EXEMPLAR} 的说明）。
 */
@Data
@Document("ai_quality_items")
public class AiQualityItem {

    // ---------------------------------------------------------------- type

    /** 单句约束：机器挖出来的、或人写的一句话 */
    public static final String TYPE_RULE = "RULE";
    /** 整段指令：人写的（原"演进变体"），可长可短 */
    public static final String TYPE_VARIANT = "VARIANT";
    /**
     * 范例提纲。
     * <p>
     * ⚠️ 这个类型**不落库**：范例池在知识域（{@code rq_gen_exemplar}），
     * 由 {@code ExemplarClient} 按需求实时检索。放这里只为让"注入网关"有一个
     * 统一的类型枚举可以判断优先级与投递层，而不是在网关里写死一个来源分支。
     */
    public static final String TYPE_EXEMPLAR = "EXEMPLAR";

    // ---------------------------------------------------------------- source

    /** 线上失败签名聚簇挖出来的（{@code issueSignatures}） */
    public static final String SOURCE_AUTO_METRIC = "auto-metric";
    /** 评测失败断言挖出来的 */
    public static final String SOURCE_AUTO_EVAL = "auto-eval";
    /** 从「改进建议」采纳时转来的（建议队列已删，仅为历史数据保留） */
    public static final String SOURCE_AUTO_SUGGESTION = "auto-suggestion";
    /**
     * 人改动的观察：{@code ai_gen_samples.diff} 跨样本聚类挖出来的。
     * <p>
     * 与 {@link #SOURCE_AUTO_METRIC} 的分工是**互补**的：
     * 那个挖「机器为什么错」（校验器报出来的错），
     * 这个挖「人为什么不满意」（校验器不报、但人会手动改掉的东西）。
     */
    public static final String SOURCE_AUTO_SAMPLE = "auto-sample";
    /** 人手写的 */
    public static final String SOURCE_MANUAL = "manual";

    // ---------------------------------------------------------------- status

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_RETIRED = "retired";

    // ---------------------------------------------------------------- verdict

    public static final String VERDICT_PENDING = "pending";
    public static final String VERDICT_EFFECTIVE = "effective";
    public static final String VERDICT_NO_EFFECT = "no_effect";
    public static final String VERDICT_WORSE = "worse";
    /** 有目标码但算不出结论（老数据兜底，新数据不再产生） */
    public static final String VERDICT_UNKNOWN = "unknown";
    /**
     * 不可度量：这条的目标在线上没有对应错误码（典型是需求类断言）。
     * <p>
     * 与 {@code pending} 的区别很关键：那个是"样本还不够，再等等"，
     * 这个是"永远等不到"。混用会让人一直等一个不会来的结论。
     */
    public static final String VERDICT_UNMEASURABLE = "unmeasurable";

    // ---------------------------------------------------------------- 层

    /** 注入到页面生成 / 修改 / 修复的 prompt */
    public static final String LAYER_ACT = "act";
    /** 注入到规划（{@code page_plan}）的 prompt：组件组合在这里定死 */
    public static final String LAYER_PLAN = "plan";
    /** 注入到 Agent 的 ReAct 决策消息 */
    public static final String LAYER_REASON = "reason";

    // ---------------------------------------------------------------- kind

    public static final String KIND_PROP_TYPE = "PROP_TYPE";
    public static final String KIND_UNKNOWN_PROP = "UNKNOWN_PROP";
    public static final String KIND_UNKNOWN_DICT = "UNKNOWN_DICT";
    public static final String KIND_CHILD_TYPE = "CHILD_TYPE";
    public static final String KIND_SCHEMA_SHAPE = "SCHEMA_SHAPE";
    public static final String KIND_ELEMENT_ID = "ELEMENT_ID";
    public static final String KIND_DATA_BINDING = "DATA_BINDING";
    public static final String KIND_REQUIREMENT = "REQUIREMENT";
    public static final String KIND_EVAL_CHECK = "EVAL_CHECK";
    public static final String KIND_ACTION = "ACTION";

    // ---------------------------------------------------------------- 身份

    @Id
    private String id;

    /**
     * 去重键：防重复挖取、防同一条建议被采纳两次。
     * <p>
     * 格式约定（迁移脚本与挖掘器都靠它识别来源）：
     * {@code item:lesson:<原dedupKey>} / {@code item:variant:<id>} /
     * {@code item:suggestion:<原dedupKey>} / {@code item:manual:<uuid>}
     */
    @Indexed(unique = true)
    private String dedupKey;

    /** pending / active / retired —— 只有三态 */
    @Indexed
    private String status;

    /** auto-metric / auto-eval / auto-suggestion / manual */
    @Indexed
    private String source;

    /** RULE / VARIANT / EXEMPLAR */
    @Indexed
    private String type;

    /**
     * 机器分类（可选）：{@code PROP_TYPE} / {@code UNKNOWN_PROP} / {@code CHILD_TYPE} /
     * {@code DATA_BINDING} / {@code REQUIREMENT} / {@code EVAL_CHECK} / {@code ACTION}。
     * <p>
     * 为什么不并进 {@code type}：{@code type} 决定**怎么注入**（单句/整段/提纲），
     * {@code kind} 决定**这条在说什么**（属性类型错了 / 数据没绑 / 需求没满足）。
     * 两者是正交的，合并会让"投递层推导"和"UI 分组"互相绑死。
     * <p>
     * 它同时是挖掘器刷新派生字段的依据：模板升级（新增映射、细化分类）要按 kind 重算
     * {@code targetCodes} 与 {@code layers}，否则老项永远停在旧口径。
     */
    private String kind;

    // ---------------------------------------------------------------- 内容

    /** 列表标题（人工可读，不注入） */
    private String title;

    /**
     * ★ 注入正文：单行、≤120 字（VARIANT 可到 2000）、必须可读。
     * <p>
     * {@code pending} 时**可为空** —— 那时它还是一条"待办"（如"提出一条变体"），
     * 不是可注入文本。采纳时必须补齐，见 {@code ItemService.decide}。
     */
    private String text;

    /** 为什么加这条（给人看，不注入） */
    private String note;

    // ---------------------------------------------------------------- 投递

    /**
     * 注入层：{@code plan} / {@code act} / {@code reason}，可多选。
     * <p>
     * 为什么不从 {@code appliesTo} 反推：场景白名单说的是"哪些场景适用"，
     * 层说的是"进哪个 prompt"。变体与规则的投递面不同，靠推导迟早错。
     */
    private List<String> layers;

    /** 场景白名单（{@code page_generate} / {@code page_plan} / {@code agent} …） */
    private List<String> appliesTo;

    /** 关键词闸门：非空时必须命中用户消息之一才注入 */
    private List<String> whenKeywords;

    /** 组件闸门（可空）；页面里没有这个组件就不注入 */
    private String component;

    /** 属性闸门（可空） */
    private String propPath;

    // ---------------------------------------------------------------- 证据

    /**
     * 自由 Map，按来源放不同内容：
     * <ul>
     *   <li>{@code auto-metric}：{count, days, firstSeen, lastSeen, samples[]}</li>
     *   <li>{@code auto-eval}：{count, runId, check, samples[]}</li>
     *   <li>{@code manual}：可空（人本身就是证据）</li>
     *   <li>变体迁入时额外带 {@code abBaseline} / {@code abCandidate} —— 历史 A/B 计量，
     *       不作为一等字段保留，但**不能丢**：丢了就再也解释不了"当初凭什么采纳它"</li>
     * </ul>
     */
    private Map<String, Object> evidence;

    private int evidenceCount;

    private int evidenceDays;

    // ---------------------------------------------------------------- 效果

    /** 目标错误码；空 = 不可度量（需求类断言在线上没有对应码） */
    private List<String> targetCodes;

    /** 或按维度度量（{@code structureRate} 等） */
    private String targetDimension;

    /** 不可度量的原因，给页面直接显示 */
    private String effectNote;

    private Double baselineRate;

    private Double effectRate;

    /** 窗口内的注入样本数（与 {@link #injectionCount} 的累计值语义不同） */
    private int effectSamples;

    /** pending / effective / no_effect / worse / unmeasurable */
    private String verdict;

    private LocalDateTime verdictAt;

    /** 连续 effective 次数：强化（毕业）的门槛之一，见设计文档 §21 */
    private int effectiveStreak;

    // ---------------------------------------------------------------- 运行统计

    /**
     * **累计**注入次数。
     * <p>
     * ⚠️ 必须单调递增，由 {@code ItemInjectionCounter} 用 {@code $inc} 维护。
     * 早先效果回写用"窗口内样本数"覆盖它，于是这个数永远在几十上下，
     * 而毕业门槛是累计 500 次 —— 一个永远达不到的门槛等于没有门槛。
     * 而且累计值**无法从历史回填**。
     */
    private int injectionCount;

    private LocalDateTime lastInjectedAt;

    /** 内容版本：迁移与人工编辑时递增，用于回答"是不是 v3 之后变差的" */
    private Integer version;

    // ---------------------------------------------------------------- 审计

    /** auto / 用户名 / manual */
    private String decidedBy;

    private LocalDateTime createdAt;

    private LocalDateTime activatedAt;

    private LocalDateTime retiredAt;

    /** manual / ignored / effect-regression / graduated / rejected-on-propose */
    private String retiredReason;

    /**
     * 生命周期事件流：{@code [{event, at, by, reason}]}，最多保留最近 20 条。
     * <p>
     * <b>为什么需要它</b>：项会经历 启用 → 停用 → 复活 → 再停用。
     * 只看 {@code retiredReason} 这一个字段，每轮都会把上一轮的覆盖掉，
     * 于是"这条为什么被停过两次"就永远查不到了 ——
     * 而"留下为什么退役的记录"正是当初不允许复活的唯一理由。
     * 记录留下来，就不必再用"禁止复活"来保住审计性。
     */
    private List<Map<String, Object>> history;

    /** 被复活的次数；页面用它提示"这条反复停用/复活过，值得看一眼" */
    private int revivedCount;

    private LocalDateTime lastRevivedAt;

    private String lastRevivedBy;

    // ---------------------------------------------------------------- 便利方法

    /** 只有"机械可判定"的自动规则允许自动启用与自动退役 */
    public boolean autoManaged() {
        return SOURCE_AUTO_METRIC.equals(source);
    }

    public boolean active() {
        return STATUS_ACTIVE.equals(status);
    }

    public boolean injectable() {
        return STATUS_ACTIVE.equals(status) && text != null && !text.isBlank();
    }

    /** 是否是合法的投递层；用于过滤调用方传来的脏值 */
    public static boolean isKnownLayer(String layer) {
        return LAYER_ACT.equals(layer) || LAYER_PLAN.equals(layer) || LAYER_REASON.equals(layer);
    }
}
