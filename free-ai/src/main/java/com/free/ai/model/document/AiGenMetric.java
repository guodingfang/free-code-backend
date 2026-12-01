package com.free.ai.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 单次生成的轻量指标记录（自成长闭环的观测底座）。
 * <p>
 * 为什么需要它：{@code ai_eval_runs} 只在「跑评测」时产生，一年也就几十条；
 * 而「生成质量有没有在变好」需要**每次生成**都留一个观测点。
 * free-ai 是所有生成的必经之路，在这里记一条最省事，不需要跨服务采集。
 * <p>
 * 刻意保持轻量（不存 schema、不存 prompt 原文）：只记判定指标与指纹，
 * 单条约几百字节，不会把 Mongo 撑大。要看成品的去看 {@code ai_messages}。
 */
@Data
@Document(collection = "ai_gen_metrics")
public class AiGenMetric {

    @Id
    private String id;

    /** {@link #outcome} 的取值常量，避免各处拼字符串拼错 */
    public static final String OUTCOME_SUCCESS = "success";
    public static final String OUTCOME_TIMEOUT = "timeout";
    public static final String OUTCOME_EMPTY = "empty";
    public static final String OUTCOME_ERROR = "error";
    public static final String OUTCOME_CANCELLED = "cancelled";

    /** {@link #source} 的取值常量 */
    public static final String SOURCE_USER = "user";
    public static final String SOURCE_EVAL = "eval";

    /** {@link #adoption} 的取值常量 */
    public static final String ADOPTION_AS_IS = "asIs";
    public static final String ADOPTION_EDITED = "edited";
    public static final String ADOPTION_DISCARDED = "discarded";

    /** AI 场景码，如 page_generate_from_plan / page_generate / page_modify */
    @Indexed
    private String scene;

    private Long userId;

    /**
     * 本次生成的**结果状态**：{@code success} / {@code timeout} / {@code empty} / {@code error} /
     * {@code cancelled}。
     * <p>
     * 为什么必须有：早期只有「成功收尾」才写埋点，超时 / 空响应 / 上游异常在收尾前就 return 了。
     * 于是 {@code sampleCount} 的真实语义是「成功完成的生成数」而不是「生成尝试数」——
     * 一天 10 次请求 3 次超时，库里只有 7 条，零错率可能 100%，而用户体感是「十次错三次」。
     * 这不是误差，是反向信号。失败也必须落一条，才能算成功率。
     * <p>
     * 历史数据没有这个字段（读取时按 {@code success} 兜底），所以聚合要兼容 null。
     */
    @Indexed
    private String outcome;

    /**
     * 观测来源：{@code user}（真实用户生成）/ {@code eval}（评测脚本）。
     * <p>
     * 为什么必须分开：评测脚本走的是和生产**完全相同**的 /api/ai/chat/stream，
     * 不区分来源的话，每跑一次全量评测就往线上指标里塞 11 条样本，
     * 把结构合法率、采用率拉向评测环境的水平。跑三轮全量，线上指标就被自己的评测淹了。
     * <p>
     * 判定方式：请求头 {@code X-Eval-Run-Id} 存在即为 eval，见 {@code EvalContext}。
     */
    @Indexed
    private String source;

    /**
     * 失败原因摘要（如 {@code "1200: AI 生成超时"}）；成功时为 null。
     * <p>
     * 与 {@link #errorCodes} 不是一回事：后者是**校验**错误码（PROP_TYPE 等），
     * 只在成功解析后有值。失败样本没有校验结果，需要单独一个字段说明为什么没拿到结果，
     * 否则「失败 30%」这句话无法下钻，也归不了因。
     */
    private String errorMessage;

    /** 校验错误数；结构化场景恒为 0 */
    private int errorCount;

    /** 校验警告数 */
    private int warningCount;

    /** 错误码列表（去重后，只留 code） */
    private List<String> errorCodes;

    /** 警告码列表（去重后，只留 code） */
    private List<String> warningCodes;

    /**
     * 问题定位明细，形如 {@code "PROP_TYPE /elementsMap/x/config/props/configField"}。
     * <p>
     * 为什么必须存：只存 code 时，统计能告诉你「有 PROP_TYPE」，但**说不出是哪个组件哪个属性**，
     * 于是改提示词、修契约都只能靠猜。存了路径，一条聚合就能回答「最近哪个属性错得最多」。
     * 只收有路径的项并去重截断（{@code MAX_ISSUE_PATHS}），避免把单条记录撑大。
     */
    private List<String> issuePaths;

    /**
     * 跨生成稳定的问题签名，形如 {@code "PROP_TYPE|ChartPro|config.props.grids"}。
     * <p>
     * 与 {@link #issuePaths} 的分工：后者带元素 id（{@code /elementsMap/el_3/...}），
     * 而 id 每次生成都变，所以它只能回答"这一次哪里错了"，无法聚簇；
     * 这条把 id 换成组件类型、去掉路径前缀，才能回答"最近哪个组件的哪个属性总出错"。
     * 规则挖取（{@code ai_gen_lessons}）只认这个字段 —— 没有它就没有可学的原料。
     */
    private List<String> issueSignatures;

    /**
     * 本次生成实际注入的规则 id（来自 {@code ai_gen_lessons}）。
     * <p>
     * 没有它，"注入组的错误率低于未注入组"这句话无法计算 —— 分组依据就是这一列。
     * 空列表与 null 语义不同：{@code null}/空都表示"没注入"，但记录 null 可以区分
     * "老数据没有这个字段"，聚合时按"未注入"处理是安全的。
     */
    private List<String> lessonIds;

    /**
     * 本次生成实际注入的变体 id（{@code ai_gen_variants}）。
     * <p>
     * A/B 双臂已移除（2026-11-30），变体的有效性不再有"跑两遍自动裁决"这条路。
     * 唯一剩下的度量方式和规则一样：按注入组 / 基线组比目标错误率。
     * 没有这一列，变体就是**完全无法度量**的一条通道 —— 只能靠人感觉。
     */
    private List<String> variantIds;

    /**
     * 本次生成"人最终保存到了哪个页面"（{@code pg_page.id}）。
     * <p>
     * 为什么必须有：用例飞轮的原料是"人认可过的页面 + 当初的需求原文"。
     * 只记 {@code traceId} 只能回溯到这次生成，取不到**人最终改完的那一版**；
     * 而这一类样本恰恰质量最高（人用它替换了模型的输出）。
     * <p>
     * 现在只记录、不做任何消费 —— 让原料开始积累。历史数据补不回来。
     */
    private String pageId;

    /**
     * 本次注入规则集的哈希（内容 + 顺序）。
     * <p>
     * 注入内容变化会改变生成行为，必须反映到 {@code fingerprint} 里，
     * 否则同一条趋势线上会混进两种不同的 prompt，看起来像"质量自己波动了"。
     */
    private String lessonSetHash;

    /** 自动修复的轮数 */
    private int repairRounds;

    /**
     * 会话与消息 id：把一次生成和「用户最后怎么用它的」对上。
     * <p>
     * 为什么必须存：采用率是唯一能回答「质量行不行」的信号——结构合法只说明能编译，
     * 只有人真的点了保存才说明有用。前端保存页面时只能拿到消息 id，
     * 没有这两个字段就无法把"采用"回写到具体那次生成上。
     */
    @Indexed
    private String conversationId;

    /**
     * 这次生成产出的助手消息 id（= {@code ai_messages._id}）。
     * <p>
     * 字段名 2026-11-26 由 {@code assistantMessageId} 统一为 {@code messageId}：
     * SSE 的 {@code meta}/{@code done}/{@code error} 与 adoption 接口都用这个名字，
     * 只有这里还叫 assistantMessageId，读代码的人要在两个名字之间换算。
     * 老数据已用 {@code $rename} 迁移，不要再改回去。
     */
    @Indexed
    private String messageId;

    /**
     * 上游编排层（free-agent）的追踪 id，来自请求头 {@code X-Trace-Id}。
     * <p>
     * 前端在编辑器里只拿得到 Agent 的 {@code runId}，拿不到本服务的
     * {@code messageId}。没有这根线，采用率就挂不回质量指标。
     * 一次 Agent 运行可能产生多条观测（plan / generate / repair），
     * 所以查的时候取**最近一条**——用户采纳的是最后一版页面。
     */
    @Indexed
    private String traceId;

    /**
     * 采用结果：{@code asIs}（原样采用）/ {@code edited}（改后采用）/ {@code discarded}（丢弃）。
     * <p>
     * null 表示前端还没上报（老数据或用户还没离开页面）。
     * 同一指标只记最终结果：用户先改后丢，应记 discarded。
     */
    private String adoption;

    /** 改动比例 0~1（仅 {@code edited} 时有意义）；用于区分"小修"与"重写" */
    private Double editedRatio;

    /**
     * 本轮注入的知识引用数（Plan 链路的 citations）。
     * <p>
     * 知识库有没有用，只能靠对比：有引用组 vs 无引用组 的质量差（{@code citationUplift}）。
     * 没有这个数，"知识库提升了质量"永远只是信仰。
     */
    private int citationCount;

    /**
     * 本轮真正作为 few-shot 注入的范例数。
     * <p>
     * <b>现在是恒 0，而且这是诚实的</b>：范例池只有写入（{@code ExemplarReporter}），
     * 从来没有读取（{@code /api/knowledge/exemplars/search} 全仓无调用、{@code markHit} 零调用）。
     * 这个字段以前取的是 {@code referencePages.size()} —— 那是"同模块已发布页面的骨架"，
     * 不是范例。两者语义完全不同：前者是结构参考，后者是 few-shot 语料。
     * 混用导致 {@code exemplarUplift} 一直在度量"参考页有没有用"，
     * 而名字和页面文案都在说"范例池有没有用"。
     * <p>
     * 参考页的数量改用 {@link #referencePageCount} 单独记。
     */
    private int exemplarHitCount;

    /**
     * 本轮注入的同模块参考页条数（{@code referencePages}）。
     * <p>
     * 这是真实在用的通道：{@code ReferencePageClient.fetch} 会返回同模块已发布页面的骨架，
     * 其中的 API / 变量字段 / requestArgs 可以直接复用。
     * 单列出来，是为了让"参考页有没有用"和"范例池有没有用"各算各的 ——
     * 前者现在有数据（虽然只有 1 个已发布页面），后者还没有。
     */
    private int referencePageCount;

    /** 解析修复是否发生过（JSON 不合法被再次要求修复） */
    private boolean parseRepaired;

    private boolean truncated;

    private long latencyMs;

    private long totalTokens;

    /**
     * 环境指纹：把「指标变化」归因到具体变量的唯一依据。
     * <p>
     * 没有它，换模型 / 改 prompt / 加注入全都落在同一条曲线上，趋势等于噪声。
     */
    private String fingerprint;

    private String model;

    private String promptVersion;

    @Indexed
    private LocalDateTime createdAt;
}
