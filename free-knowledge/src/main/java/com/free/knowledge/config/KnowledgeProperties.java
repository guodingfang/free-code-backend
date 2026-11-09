package com.free.knowledge.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * free-knowledge 业务参数。
 * <p>
 * 本地 {@code application.yml} 与 {@code docs/nacos/free-knowledge.yml} 各有一份，
 * Nacos 会覆盖本地；改切块参数时两处都要同步。
 */
@Data
@Component
@ConfigurationProperties(prefix = "knowledge")
public class KnowledgeProperties {

    private Ingest ingest = new Ingest();
    private Chunk chunk = new Chunk();
    private Internal internal = new Internal();
    private Embedding embedding = new Embedding();
    private Qdrant qdrant = new Qdrant();
    private Upload upload = new Upload();
    private Confluence confluence = new Confluence();

    @Data
    public static class Ingest {
        /** 单篇 Markdown 的字符上限 */
        private int maxContentChars = 2_000_000;
    }

    @Data
    public static class Chunk {
        /** 目标块大小（字符） */
        private int targetSize = 500;
        /** 单块硬上限 */
        private int maxSize = 800;
        /** 低于该长度的文本块尽量与上一块合并 */
        private int minSize = 120;
        /** 相邻文本块重叠字符数 */
        private int overlap = 60;
        /** 表格等无法自然切分时的绝对上限 */
        private int maxChunkChars = 4_000;
    }

    @Data
    public static class Internal {
        /** /internal/** 调用凭证；为空时内部接口拒绝所有请求 */
        private String token = "";
    }

    /**
     * 文件上传（P2）。
     * <p>
     * 与 {@code spring.servlet.multipart.*} 互为兜底：multipart 限制在容器层拦截，
     * 这里再做一次业务校验，避免依赖环境配置。
     */
    @Data
    public static class Upload {
        /** 单文件字节上限，默认 50MB */
        private long maxFileBytes = 50L * 1024 * 1024;
        /** 单个 PDF 的页数上限，防止超大文件拖垮解析 */
        private int maxPdfPages = 500;
        /** 允许上传的扩展名（小写，不含点） */
        private List<String> allowedExtensions = new ArrayList<>(
                List.of("md", "markdown", "txt", "pdf", "docx"));
    }

    /**
     * Confluence 拉取（P2）。
     * <p>
     * base-url / token 只能来自环境或 Nacos，禁止从请求传入；
     * enabled=true 时 host-allowlist 必须包含 base-url 的 host，防止 SSRF。
     */
    @Data
    public static class Confluence {
        private boolean enabled = false;
        private String baseUrl = "";
        /** PAT；未配置 username 时使用 Bearer */
        private String token = "";
        /** 配置后使用 Basic base64(username:token)，Confluence Cloud 常用 */
        private String username = "";
        private List<String> hostAllowlist = new ArrayList<>();
        private Duration connectTimeout = Duration.ofSeconds(3);
        private Duration readTimeout = Duration.ofSeconds(15);
        /** 列表接口每页大小，Confluence 建议 <= 100 */
        private int pageSize = 50;
        /** 单次空间同步最多处理的页面数 */
        private int maxPagesPerSync = 200;
        /** 单页 storage 内容字符上限 */
        private int maxPageChars = 5_000_000;
        /** 单页失败时是否中断整批 */
        private boolean failFast = false;
        /** 空间同步是否为每个页面单独记 ingest 任务（默认只记汇总任务） */
        private boolean recordPageJobs = false;
        /** 空间同步租约 TTL：同一 spaceKey 同时只允许一轮同步 */
        private Duration syncLockTtl = Duration.ofMinutes(30);
    }

    /**
     * 向量化配置（P1）。
     * <p>
     * 与 LLM 凭据完全分离：这里只使用独立的 embedding 服务地址与密钥，
     * 不允许复用 LLM 的 {@code AI_API_KEY}，也不允许把密钥写进仓库。
     * 关闭或未配置 base-url 时，检索自动退回 keyword。
     */
    @Data
    public static class Embedding {
        private boolean enabled = false;
        /** 含 /v1 的 embeddings 兼容地址，例如 http://host:port/v1 */
        private String baseUrl = "";
        /** 相对路径，默认 /embeddings */
        private String path = "/embeddings";
        /** 独立密钥；仅用于 embedding 服务 */
        private String apiKey = "";
        private String model = "BAAI/bge-m3";
        /** 期望维度；实际返回不一致时探测接口会提示，但以实际值为准 */
        private int dimension = 1024;
        private Duration connectTimeout = Duration.ofSeconds(2);
        private Duration readTimeout = Duration.ofSeconds(15);
        /** 批量向量化时每批的 chunk 数 */
        private int batchSize = 16;
        /** 单次 embed 重建最多处理的 chunk 数，超出提示分批 */
        private int maxChunksPerRun = 5000;
        /** 阶段 2：导入 / 重建索引后的定时增量向量化 */
        private Auto auto = new Auto();

        /**
         * 定时增量任务（方案 C）。
         * <p>
         * 只补当前版本、未 embedded 或失败 / 模型维度不一致的切块；不阻塞导入与重建索引。
         * 多实例通过 Redis 租约互斥，租约需覆盖单轮最长耗时。
         */
        @Data
        public static class Auto {
            private boolean enabled = true;
            /** 两轮之间的间隔（fixedDelay，上一轮结束后再计时） */
            private Duration interval = Duration.ofMinutes(5);
            /** 应用启动后的首次延迟，避免与启动期其它任务抢资源 */
            private Duration initialDelay = Duration.ofMinutes(1);
            /** 单轮最多处理的切块数；剩余留到下一轮，避免长时间占用线程 */
            private int maxChunksPerRun = 500;
            /** 多实例互斥租约；应大于单轮最长耗时 */
            private Duration lockTtl = Duration.ofMinutes(10);
        }
    }

    /**
     * Qdrant 派生索引配置（P1）。
     * <p>
     * MySQL 始终是事实源；Qdrant 不可用时检索自动退回 keyword。
     * collection 名带版本后缀，换模型/维度时新建 collection 并重嵌，不原地修改。
     */
    @Data
    public static class Qdrant {
        private boolean enabled = false;
        /** 内网地址，例如 http://qdrant:6333 */
        private String url = "";
        /** API key；为空时按 Qdrant 未开认证处理 */
        private String apiKey = "";
        private String collection = "rq_chunks_v1";
        private Duration connectTimeout = Duration.ofMillis(500);
        private Duration readTimeout = Duration.ofMillis(1500);
        /** 单次向量召回的候选数 */
        private int topK = 50;
    }
}
