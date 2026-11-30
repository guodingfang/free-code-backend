package com.free.eval.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

/**
 * 一次评测运行任务（页面「跑评测」按钮 / runner 拉取执行）。
 * <p>
 * 为什么需要它，而不是让页面直接调脚本：脚本要跑 6–15 分钟、要烧 20 万 token，
 * HTTP 请求撑不到那时候。任务表把"发起"和"执行"解耦：
 * 页面只负责排队，runner 拉任务、报进度，两边都只看 Mongo。
 * <p>
 * 为什么用拉模式而不是让 Java 起进程：浏览器烟测需要 Chrome、需要能访问编辑器 9538，
 * 应用容器里通常两样都没有。拉模式下 runner 可以部署在任意一台有浏览器的机器上，
 * 应用侧只依赖 Mongo —— 和「评测结果落库、不依赖磁盘挂载」是同一个思路。
 */
@Data
@Document(collection = "ai_eval_run_tasks")
public class AiEvalRunTask {

    @Id
    private String id;

    public static final String MODE_STRUCT = "struct";
    public static final String MODE_FULL = "full";
    public static final String MODE_AB = "ab";

    /** 对外任务号，用 id 即可，但单列一个字段便于前端展示与日志检索 */
    @Indexed(unique = true)
    private String taskId;

    /**
     * 状态机：{@code queued → running → succeeded / failed / cancelled}。
     * <p>
     * 取消只在 queued 与 running 生效；succeeded/failed/cancelled 是终态，不可再变。
     */
    @Indexed
    private String status;

    /**
     * 运行模式：
     * <ul>
     *   <li>{@code struct}：生成 + 结构校验 + 能力规则 + 漂移（不需要 Chrome）</li>
     *   <li>{@code full}：struct + 浏览器烟测（需要 runner 那台机器有 Chrome）</li>
     *   <li>{@code ab}：变体 A/B 两臂（基线不注入 / 候选注入），跑完自动裁决</li>
     * </ul>
     */
    private String mode;

    /**
     * {@code mode=ab} 时要验证的变体 id。
     * <p>
     * 为什么 A/B 也走任务队列，而不是让人去跑脚本：
     * 前端原来有个「标记测试中」按钮，它只改一个字符串、不触发任何生成——
     * 用户以为测了，其实什么都没发生，而「采纳」却会**立即**影响所有生产生成。
     * 把 A/B 做成任务后，页面点「发起 A/B」就是真的在跑，跑完状态自动落定。
     */
    private String variantId;

    /**
     * 规则注入模式：{@code auto}（默认，注入学到的规则）/ {@code off}（不注入）。
     * <p>
     * <b>为什么这是一个任务级参数</b>：要证明"规则真的改善了生成"，
     * 唯一站得住的做法是同一批题跑两臂（开 / 关），再比差值。
     * 把这组两臂跑成两次独立任务、靠人肉记住"哪次是开着的"，
     * 迟早会把两组数据混在一起 —— 那样得出的结论比没有结论更糟。
     */
    private String lessonMode;

    public static final String LESSON_AUTO = "auto";
    public static final String LESSON_OFF = "off";

    /** 要跑的 caseId 列表（JSON 数组）；空数组表示全集 */
    private String caseIdsJson;

    /** 重复轮次，≥1；多轮是为了看波动（单次通过率不可用于判断改进） */
    private int repeat;

    /** 本次预计跑多少条用例（用于进度百分比） */
    private int total;

    /** 已完成条数 */
    private int done;

    /**
     * 当前阶段码（机器可读），取值见 {@link com.free.eval.support.EvalStage}。
     * <p>
     * ⚠️ 这里刻意**只放枚举码**，不放中文：早期这个字段被写成自由文本
     * （{@code "生成中"} / {@code "已完成 P2-G09"}），且与旧 runner 的英文值混在一起，
     * 前端拿枚举映射时除三个英文值外全落空。展示文案改由 {@link #stageText} 承担。
     */
    private String stage;

    /**
     * 阶段的中文文案（给人看，可含动态内容如用例 id、裁决结果）。
     * <p>
     * 与 {@link #stage} 的分工：{@code stage} 决定逻辑与图标，本字段只用于展示。
     * 可为 null（老数据没有），前端此时按 {@code stage} 自己映射中文。
     */
    private String stageText;

    /**
     * 当前正在跑哪条用例（如 {@code P2-G11}）。
     * <p>
     * 为什么需要它：进度百分比只回答"跑了多少"，回答不了"为什么停着"。
     * 全量里 G11（page_modify）单条可能要 3 分钟，此时进度会从 91% 长时间不动——
     * 用户看到的和"卡在 0%"一模一样，于是去点取消，白烧一次全量的 token。
     * 显示"正在生成 P2-G11"就能让人知道它在干活。
     */
    private String currentCase;

    /** 完成后关联的 ai_eval_runs.runId */
    private String runId;

    /** 失败原因（status=failed 时） */
    private String error;

    private String createdBy;

    /**
     * 租约：runner 认领后持有，过期可被其它 runner 抢占。
     * <p>
     * 用租约而不是"谁先读到谁执行"，是因为 runner 可能崩溃、重启、断网——
     * 没有过期机制的话，一条 running 任务会永久卡住，页面一直转圈。
     */
    private String leaseOwner;

    private LocalDateTime leaseUntil;

    private LocalDateTime heartbeatAt;

    private LocalDateTime createdAt;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;
}
