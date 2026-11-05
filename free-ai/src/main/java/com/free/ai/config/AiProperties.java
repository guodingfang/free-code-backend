package com.free.ai.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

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
    private Knowledge knowledge = new Knowledge();

    @Data
    public static class Provider {
        private String name = "new-api";
        /** 已包含 /v1 */
        private String baseUrl;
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
        /** baseUrl 的 host 必须在此列表中，防止配置被改成 SSRF 目标 */
        private List<String> hostAllowlist = new ArrayList<>();
    }

    @Data
    public static class Models {
        private String defaultModel = "deepseek-flash";
        private List<String> allowed = new ArrayList<>();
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
        private Duration streamLockTtl = Duration.ofSeconds(300);
        private int maxConcurrentStreams = 50;
        private boolean failOpen = true;
        private int heartbeatSeconds = 15;
    }

    @Data
    public static class Mongo {
        private boolean ensureIndexes = true;
    }

    /**
     * free-knowledge 只读接入配置。
     * <p>
     * 目前只用于补齐页面场景缺失的 {@code componentCatalog}；知识域不可用时静默降级，
     * 不影响生成。调用方不得复用 LLM WebClient，避免把模型密钥带到知识域。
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
    }
}
