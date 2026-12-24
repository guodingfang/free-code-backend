package com.free.ai.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 服务配置。
 * <p>
 * 密钥只从环境变量 / Nacos 注入；这里保留空默认值，缺失时服务照常启动，
 * 由 {@code /api/ai/config} 暴露 enabled=false，流接口返回业务错误。
 */
@Data
@ConfigurationProperties(prefix = "ai")
public class AiProperties {

    /** 总开关；关闭时不检查配额，也不允许发起流式请求 */
    private boolean enabled = true;

    private Provider provider = new Provider();
    private Models models = new Models();
    private Map<String, SceneOptions> scenes = new LinkedHashMap<>();
    private Stream stream = new Stream();
    private Limits limits = new Limits();
    private Mongo mongo = new Mongo();
    private Images images = new Images();
    private Knowledge knowledge = new Knowledge();
    private Validation validation = new Validation();
    private Semantics semantics = new Semantics();
    private Variants variants = new Variants();
    private Lessons lessons = new Lessons();
    private Exemplars exemplars = new Exemplars();
    private Materials materials = new Materials();

    @Data
    public static class Provider {
        /** 展示名称，仅用于 /api/ai/config，不参与协议选择 */
        private String name = "chat-completions";
        /** 上游 base URL，已包含 /v1 */
        private String baseUrl;
        /** 标准对话接口路径 */
        private String chatPath = "/chat/completions";
        private String apiKey;
        private Duration connectTimeout = Duration.ofSeconds(5);
        /** 首字节/响应头超时 */
        private Duration responseTimeout = Duration.ofSeconds(60);
        /** 整个流的最长时长 */
        private Duration streamTimeout = Duration.ofSeconds(180);
        /** 两个 chunk 之间的空闲超时 */
        private Duration idleTimeout = Duration.ofSeconds(60);
        private int maxInMemorySize = 1024 * 1024;
        /** 仅内网 HTTP 网关需要打开；生产环境应关闭 */
        private boolean allowInsecureBaseUrl = false;
        /**
         * baseUrl 的 host 白名单，防止配置被改成 SSRF 目标。
         * 为空时信任当前配置的 baseUrl（只校验协议），非空时严格匹配。
         */
        private List<String> hostAllowlist = new ArrayList<>();
    }

    @Data
    public static class Models {
        /** 场景未显式指定 model 时使用；为空时取 allowed 的第一个 */
        private String defaultModel;
        /** 允许的模型清单；为空表示不限制 */
        private List<String> allowed = new ArrayList<>();

        /**
         * 解析实际生效的默认模型。
         * 只配置 {@code allowed} 时，第一个模型作为默认值，避免换模型时还要同步改默认项。
         */
        public String effectiveDefaultModel() {
            if (StringUtils.hasText(defaultModel)) {
                return defaultModel;
            }
            if (allowed != null) {
                for (String item : allowed) {
                    if (StringUtils.hasText(item)) {
                        return item;
                    }
                }
            }
            return defaultModel;
        }
    }

    @Data
    public static class SceneOptions {
        private String model;
        private Integer maxTokens = 8192;
        private Double temperature = 0.2;
        private boolean jsonMode = true;
    }

    /**
     * SSE 输出节奏控制。
     * <p>
     * 上游 token 到达速度可能远快于人眼阅读速度，这里把 delta 事件按固定速率重新分片发送，
     * 让前端逐字呈现。只影响网络输出节奏，不影响最终 {@code done.result}。
     * 为避免拖长整体耗时，超出 {@code maxExtraDelay} 或积压超过 {@code maxBufferChars} 时
     * 会直接全量下发。
     */
    @Data
    public static class Stream {
        /** 是否启用匀速输出 */
        private boolean throttleEnabled = true;
        /** 单个 delta 事件最多包含的字符数 */
        private int chunkChars = 3;
        /** 两次 delta 事件的间隔 */
        private Duration interval = Duration.ofMillis(20);
        /** 单个流累计产生的额外延迟上限，超过后不再限速 */
        private Duration maxExtraDelay = Duration.ofSeconds(15);
        /** 待发送积压字符数上限，超过后直接全量下发 */
        private int maxBufferChars = 4096;
    }

    @Data
    public static class Limits {
        private int maxInputChars = 60000;
        private int maxContextBytes = 128 * 1024;
        private int maxSchemaBytes = 256 * 1024;
        private int maxHistoryMessages = 8;
        private int maxHistoryChars = 12000;
        private int dailyRequests = 200;
        private long dailyTokens = 2_000_000L;
        /**
         * 单个用户同时在跑的生成流上限。每个流在 Redis ZSET 里占一个 member，
         * 超限的请求直接返回 1200，不排队。Agent 编排一次 run 只占一个流，
         * 因此该值同时决定「一个用户能同时跑几个 Agent 任务」。
         */
        private int maxStreamsPerUser = 3;
        /**
         * 流锁 TTL。心跳（heartbeat-seconds，默认 15s）会周期性续期，
         * 因此这里只需覆盖「两次心跳之间」：进程崩溃 / 线程卡死后锁会自动过期，
         * 不会让同一用户在整段 TTL 内都被「并发已满」挡住。
         */
        private Duration streamLockTtl = Duration.ofSeconds(120);
        private int maxConcurrentStreams = 50;
        private boolean failOpen = true;
        private int heartbeatSeconds = 15;
    }

    @Data
    public static class Mongo {
        private boolean ensureIndexes = true;
    }

    /**
     * AI 参考图（给模型看的图片输入）。
     * <p>
     * ⚠️ 与未来的物料系统是两件事：物料永久、进 PageSchema、按 code 引用；
     * 参考图临时（TTL）、只在请求参数里出现、绝不进 PageSchema。
     * 因此这里用独立的 {@code ai_images} 集合与 bucket，不要混用。
     * <p>
     * 关闭后：上传返回 1200；请求里的 imageIds 被忽略并记 warning，生成退化为纯文本。
     */
    @Data
    public static class Images {
        private boolean enabled = true;
        /** 单张图片字节上限 */
        private long maxBytes = 4L * 1024 * 1024;
        /** 单次生成请求最多带几张 */
        private int maxCount = 4;
        /** 保留时长；过期由 Mongo TTL 索引清理 */
        private Duration ttl = Duration.ofDays(7);
        /** GridFS bucket 名 */
        private String bucket = "ai_images";
        /** 允许的 MIME；实际以魔数为准，Content-Type 只作参考。
         *  只收 png / jpeg：这两种 ImageIO 能直接读宽高，webp 需要额外解码库，暂不支持。 */
        private List<String> allowedTypes = new ArrayList<>(
                List.of("image/png", "image/jpeg"));
        /** 单图像素上限，防解压炸弹 */
        private long maxPixels = 40_000_000L;
    }

    /**
     * free-knowledge 只读接入配置。
     * <p>
     * 用于补齐页面场景缺失的 {@code componentCatalog}、Plan 阶段的知识引用检索，
     * 以及校验时按类型读取组件契约。知识域不可用时静默降级，不影响生成。
     * 调用方不得复用 LLM WebClient，避免把模型密钥带到知识域。
     */
    @Data
    public static class Knowledge {
        private boolean enabled = true;
        /** Nacos 服务名（不带协议和端口） */
        private String serviceId = "free-knowledge";
        private Duration connectTimeout = Duration.ofMillis(500);
        private Duration readTimeout = Duration.ofMillis(1500);
        /** 单次拉取的最大组件数，防止上下文超限 */
        private int maxComponents = 200;
        /** 成功结果的缓存时长 */
        private Duration cacheTtl = Duration.ofMinutes(5);
        /** 失败 / 空结果的负缓存时长 */
        private Duration failureCacheTtl = Duration.ofSeconds(30);
        /** /internal/** 凭证；与 free-knowledge 的 knowledge.internal.token 一致 */
        private String internalToken = "";
        /** Plan 阶段是否调用 /internal/knowledge/retrieve 取引用 */
        private boolean retrieveEnabled = true;
        /** 单次检索返回的 chunk 数（free-knowledge 上限 20） */
        private int retrieveTopK = 8;
        /** 检索调用的读超时（与组件目录分开，检索更慢） */
        private Duration retrieveTimeout = Duration.ofMillis(2500);
        /** 组件契约（components/detail）缓存时长 */
        private Duration contractCacheTtl = Duration.ofMinutes(5);
        /** 契约拉取失败的负缓存时长 */
        private Duration contractFailureCacheTtl = Duration.ofSeconds(30);
    }

    /**
     * 生成结果的确定性校验与修复配置。
     * <p>
     * 资源存在性来自 free-page；不可达时降级为 warning，不把生成结果判死。
     */
    @Data
    public static class Validation {
        private boolean enabled = true;
        /** free-page 的 Nacos 服务名 */
        private String pageServiceId = "free-page";
        private Duration connectTimeout = Duration.ofMillis(500);
        private Duration readTimeout = Duration.ofSeconds(2);
        /** 资源清单缓存时长 */
        private Duration cacheTtl = Duration.ofMinutes(5);
        /** 资源清单拉取失败的负缓存时长 */
        private Duration failureCacheTtl = Duration.ofSeconds(30);
        /** 单类资源最多拉取的条数；超出时无法确认缺失，降级为 unreachable */
        private int maxResources = 500;
        /** 生成后最多自动修复轮次 */
        private int maxRepairRounds = 1;
        /** 已耗时超过总预算的该比例时跳过修复 */
        private double repairBudgetRatio = 0.7;
    }

    /**
     * 业务语义注入（P2）。
     * <p>
     * 组件目录之外，再按需把「字典项、数据源契约、指标定义」带进 Plan / 生成上下文。
     * 所有上限都按「条数 + 字节」双重约束，超限只丢弃并告警，不阻塞生成。
     */
    @Data
    public static class Semantics {
        private boolean enabled = true;
        /** 单次注入的字典类型数上限 */
        private int maxDictTypes = 20;
        /** 每个字典最多注入的选项数 */
        private int maxDictItemsPerType = 50;
        /** 字典项总字节上限 */
        private int maxDictBytes = 8 * 1024;
        /** 单次注入的数据源契约数上限 */
        private int maxDataSources = 10;
        /** 单个契约裁剪后的字节上限 */
        private int maxContractBytes = 4 * 1024;
        /** 契约总字节上限 */
        private int maxContractTotalBytes = 20 * 1024;
        /** 单次注入的指标数上限 */
        private int maxMetrics = 10;
        /** 指标总字节上限 */
        private int maxMetricBytes = 8 * 1024;
        /** 契约裁剪的字段深度 */
        private int maxContractDepth = 3;
        /** 契约裁剪的字段数上限 */
        private int maxContractFields = 50;
    }

    /**
     * 自动演进的变体（P5 自治闭环）。
     * <p>
     * 变体 = 一段可被采纳的附加指令。采纳后由 {@code GenVariantInjector}
     * 拼进页面场景的 prompt；A/B 用真实生成的错误数/警告数裁决，
     * 所以「自动采纳」不会只凭直觉改行为。
     */
    @Data
    public static class Variants {
        /** 总开关：关掉后已采纳的变体也不注入（用于一键回退到基线行为） */
        private boolean enabled = true;
        /** 最多同时注入几条已采纳变体，防止 prompt 无限膨胀 */
        private int maxAdopted = 3;
        /** 注入内容总字符上限 */
        private int maxInjectChars = 2000;
        /** A/B 判定阈值：候选比基线多修好这么多条错误/警告才算「显著更好」 */
        private int adoptThreshold = 1;
        /** A/B 每组跑几条用例 */
        private int abCaseCount = 3;
    }

    /**
     * 学到的规则（{@code ai_gen_lessons}）。
     * <p>
     * 与变体的分工：变体是「人写整段 + A/B 验证」；规则是「机器挖单条 + 目标码度量」。
     * 变体的 A/B 只跑 3 条题（{@code abCaseCount}），分辨不出 2pt 级别的改善；
     * 规则走的是"线上注入组 vs 未注入组"的大样本对比，才能看出单条有没有用。
     * <p>
     * 两者在注入时互斥去重，所以同时开启不会出现"同一句话被说两遍"。
     */
    @Data
    public static class Lessons {
        /** 总开关：关掉后任何规则都不注入（一键回到基线行为） */
        private boolean enabled = true;
        /**
         * 单层最多注入几条。
         * <p>
         * 由 5 提到 8（2026-12-24）：46 个已发布页面归纳出的规则已超过 30 条，
         * 5 条槽位下大量与本题直接相关的规则（分页/弹框/动态列/条件渲染）挤不进来；
         * 字符预算仍是硬闸（默认 1200），所以真正的上限由预算决定，而不是条数。
         */
        private int maxLessons = 8;
        /** act/plan 层注入内容总字符上限 */
        private int maxInjectChars = 1200;
        /** reason 层（ReAct 决策消息）的字符上限：决策只用 256 token 输出，不能挤占它 */
        private int maxReasonChars = 600;
        /** 自动启用的最少证据条数（只有 mechanical 类会自动启用） */
        private int autoActivateMinCount = 5;
        /** 自动启用的最少观察天数：一天的样本不足以排除偶然 */
        private int autoActivateMinDays = 2;
        /** 效果回写的最少样本数（注入组） */
        private int effectMinSamples = 30;
        /** 效果回写的显著幅度：2pt，与建议队列的 MIN_EFFECT 保持一致 */
        private double effectThreshold = 0.02;
        /** 规则集缓存时长：每次生成都要读，但改一条规则不该等太久才生效 */
        private Duration cacheTtl = Duration.ofSeconds(30);
        /** 挖取窗口（天） */
        private int mineDays = 7;
        /**
         * 注入计数落库间隔。
         * <p>
         * 每次生成都 {@code $inc} 一次会把写压力放到最热路径；这里在内存累加、
         * 每 60 秒批量落库一次。代价是页面上的"已注入 N 次"最多滞后 1 分钟。
         */
        private long injectFlushMs = 60_000L;
        /** 首次落库延迟：避开启动瞬间的索引初始化 */
        private long injectFlushInitialDelayMs = 30_000L;
    }

    /**
     * 范例池注入（few-shot 的结构提纲）。
     * <p>
     * 只注入**提纲**不注入完整 schema：一条范例是一整份 PageSchema（几万字），
     * 塞进上下文会把一次生成吃掉一大半，而模型真正需要的只是"这类页面长什么样"。
     */
    @Data
    public static class Exemplars {
        /** 总开关：关掉后不检索范例池（池子里的数据保留） */
        private boolean enabled = true;
        /** 最多注入几条提纲 */
        private int max = 2;
        /** 提纲段的字符上限（含标题）：几十个字符一条，超过说明拼接出了问题 */
        private int maxChars = 260;
    }

    /**
     * 物料目录注入（图片 / 图标 / JSON）。
     * <p>
     * 物料来自 free-page 的共享物料库，按 {@code moduleId} 映射到空间；
     * 只把与当前需求相关的少量素材放进 {@code platformResources.materials}。
     */
    @Data
    public static class Materials {
        /** 总开关：关掉后生成上下文不再带物料 */
        private boolean enabled = true;
        /** 单次最多注入的图标数 */
        private int maxIcons = 6;
        /** 单次最多注入的图片数 */
        private int maxImages = 4;
        /** 单次最多注入的 JSON 素材数 */
        private int maxJson = 2;
    }
}
