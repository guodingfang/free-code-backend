package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 生成质量的**判据**（进库，不写死在代码里）。
 * <p>
 * 为什么必须进库：判据会变 —— 今天认为「有数据来源」算可用，明天可能要求「必须能渲染」；
 * 现在豁免 G08/G10，以后修好了要取消豁免。写死在脚本里意味着改一次判据要改代码、提交、
 * 重新部署，而且**历史结论无法复现**（没人记得三个月前用的是哪套判据）。
 * 进库之后：改判据只是改数据，每次评测还能记下用的是哪一版（{@link #version}）。
 * <p>
 * 刻意只存「怎么判」，不存「判什么」：用例与断言在 {@code ai_eval_case_sets}，
 * 两者分开 —— 换一批用例不该动判据，改判据也不该动用例。
 */
@Data
@Document(collection = "ai_eval_policy")
public class AiEvalPolicy {

    @Id
    private String id;

    /** 版本号，随判据变更递增；评测结果里记下它，历史结论才可复现 */
    @Indexed
    private String version;

    /** 同一时刻只有一份生效 */
    private Boolean active;

    /**
     * 决定「可用」的检查项 —— **只有这些进可用率**。
     * <p>
     * 判据是「用户拿到页面能不能用」，不是「像不像某条用例」。
     * 组件选型、具体接口、字段名属于观察项，不在此列。
     */
    private List<String> usableChecks;

    /** 构成「结构合法」的检查项（漂移看板旧口径读它，现用于结构通过率） */
    private List<String> schemaChecks;

    /** 需要数据来源的组件类型：页面有它们就意味着要展示数据，全是空壳则不可用 */
    private List<String> dataComponentTypes;

    /** 可用率低于此值视为回退（0~1）；null 表示不告警 */
    private Double minUsableRate;

    /**
     * 允许「不可用」的用例 id（已知问题，不触发回退告警）。
     * <p>
     * ⚠️ 这是历史遗留的豁免，不是设计目标。用例修好后应当从这里删掉 ——
     * 放在库里正是为了能被删，而不是永久埋在代码里。
     */
    private List<String> allowedUnusableCases;

    /**
     * 允许的接口路径前缀，用于「有没有编造接口」这条断言。
     * <p>
     * 早期这段判断把 {@code /api/newEnergyShaanxi/} 硬编码在 Node 脚本里 ——
     * 换个业务模块就得改代码、还得记得改。放进判据之后，它跟着业务域走，
     * 换模块只改数据。
     * <p>
     * 为空时该断言判**通过**：拿不到前缀清单不等于页面有错，
     * 否则换个模块没配前缀就整批评测全红，人就会开始忽略红色。
     */
    private List<String> apiUrlPrefixes;

    /**
     * 漂移判定阈值（0~1）：结构变化比例超过它即判「不稳定」。
     * <p>
     * 原来写死在 {@code scripts/eval/drift-lib.mjs} 的 {@code DEFAULT_DRIFT_THRESHOLD}。
     * 阈值是**判据**不是算法：改一次阈值不该走「改代码 → 提交 → 部署」。
     * 算法（怎么算这个比例）留在代码里，因为它需要单测与 review。
     */
    private Double driftThreshold;

    /**
     * 允许出现破坏性变更的用例 id（已知不稳定）。
     * <p>
     * 原来写死在 {@code drift-lib.mjs} 的 {@code DEFAULT_ALLOWED_BREAKING}。
     * 写死的最大问题不是"改起来麻烦"，而是**没人知道有这份名单** ——
     * 新来的同学看到 G08 一直漂移，会以为是真的回归。放进库并在页面可见，它才会被清理。
     */
    private List<String> allowedBreaking;

    /**
     * 用例未声明 {@code maxWarnings} 时的默认值。
     * <p>
     * 原来每条用例各写一个 12 这类魔数，改口径要改 11 处。统一在这里给默认值，
     * 用例只在确实需要例外时覆盖。
     */
    private Integer defaultMaxWarnings;

    private String updatedBy;

    private LocalDateTime updatedAt;

    private LocalDateTime createdAt;
}
