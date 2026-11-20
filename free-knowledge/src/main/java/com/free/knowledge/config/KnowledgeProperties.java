package com.free.knowledge.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    private Ocr ocr = new Ocr();
    private Yuque yuque = new Yuque();
    private Reference reference = new Reference();

    /**
     * 参考页面（供 free-ai 规划时做 few-shot）。
     */
    @Data
    public static class Reference {
        /**
         * 相关性门槛：丢弃低于「本次最高分 × minRatio」的候选。
         * <p>
         * ngram 会让「组件 / 页面 / 系统」这类通用词也命中，实测「系统里有哪些组件」
         * 对只有 1 条记录的库也能拿到分数。用相对门槛把它们压掉。
         * 设 0 表示不做过滤（不推荐，等于只看是否命中）。
         */
        private double minRatio = 0.35;
    }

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
                List.of("md", "markdown", "txt", "pdf", "docx",
                        "png", "jpg", "jpeg", "bmp", "tiff", "tif"));
    }

    /**
     * OCR（扫描件 / 图片）配置。
     * <p>
     * 识别在独立的 Python 服务 {@code free-ocr} 里完成；本服务只做页图渲染、调用与编排。
     * 关闭或未配置 base-url 时，扫描件 / 图片直接返回 1203，其它格式行为不变。
     * <p>
     * 与 embedding 一样：base-url 只能来自环境或 Nacos，禁止从请求传入；
     * 也不要复用 LLM / embedding 的凭据。
     */
    @Data
    public static class Ocr {
        private boolean enabled = false;
        /** free-ocr 地址，例如 http://free-ocr:8086（生产）或 http://localhost:8086（IDE） */
        private String baseUrl = "";
        /** 识别接口相对路径 */
        private String path = "/ocr";
        /** 可选；非空时以 X-Internal-Token 发送，需与 free-ocr 的 FREE_OCR_INTERNAL_TOKEN 一致 */
        private String apiKey = "";
        /** 声明用哪个引擎；只用于展示与 parserVersion，实际以服务端为准 */
        private String engine = "rapidocr";
        private String lang = "ch";
        private Duration connectTimeout = Duration.ofSeconds(2);
        private Duration readTimeout = Duration.ofSeconds(60);
        /** /health 探测超时；必须短，状态接口不能拖住前端 */
        private Duration probeTimeout = Duration.ofSeconds(2);
        /** 单文档 OCR 页数上限（PDF） */
        private int maxPages = 50;
        /**
         * 同步返回的最大页数；超过时提示改用异步任务。
         * <p>
         * P2 接入 {@code rq_task(document_ocr)} 后才下调（计划 5）；
         * 当前异步链路未上线，默认与 {@link #maxPages} 相同，避免扫描件被直接拒收。
         */
        private int maxSyncPages = 50;
        /** PDF 渲染 DPI；200 足够 OCR，越高越慢越占内存 */
        private int dpi = 200;
        /** 单页渲染后的像素上限，防渲染 OOM */
        private long maxPixelsPerPage = 40_000_000L;
        /** 单张图片字节上限（独立的第二道校验，与上传总上限无关） */
        private long maxImageBytes = 10L * 1024 * 1024;
        /** 同时进行的 OCR 调用数上限；超出排队等待，等待超时返回 1204 */
        private int maxConcurrency = 2;
        /** 队列等待超时 */
        private Duration acquireTimeout = Duration.ofSeconds(30);
        /** 低于该平均置信度的页只记 warning，不阻断入库 */
        private double minConfidence = 0.6;
        /** 低于该字符数的页只记 warning */
        private int minCharsPerPage = 20;
        /** 是否把扫描件原文存 Mongo GridFS（异步重试 / 页码溯源用，P2 生效） */
        private boolean storeOriginal = true;
        /** 原件所在的 GridFS bucket；独立 bucket 便于按生命周期清理 */
        private String originalBucket = "rq_doc_originals";
        /** 原件保留天数；0 表示跟随文档（删除文档时一并删） */
        private int originalRetentionDays = 30;
        /** 异步任务：单文档 OCR 超过 {@link #maxSyncPages} 页时入队，这条控制是否启用异步 */
        private boolean asyncEnabled = true;
        /** /ocr/status 探测结果缓存秒数 */
        private int statusCacheSeconds = 30;
        /** 预留：Markdown 里插入 `<!-- page:N -->` 页标记（P2 与 chunk 页范围一起打开） */
        private boolean pageMarkers = false;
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
     * 语雀知识库拉取。
     * <p>
     * base-url / cookie 只能来自环境或 Nacos，禁止从请求传入；
     * enabled=true 时 host-allowlist 必须包含 base-url 的 host，防止 SSRF。
     * <p>
     * 语雀没有开放 OpenAPI 时可用的个人 Token（企业未付费会返回
     * {@code Unpaid organization not allow to access open api}），因此这里只支持
     * 浏览器 Cookie 方式：Cookie 相当于登录凭证，绝不写进仓库，也不出现在日志 / 响应里。
     */
    @Data
    public static class Yuque {
        private boolean enabled = false;
        /** 如 https://fxcktc.yuque.com（企业私有域），不带尾部斜杠 */
        private String baseUrl = "";
        /** 完整 Cookie 串（_yuque_session + yuque_ctoken）；读文档缺 ctoken 也可能可用，写操作必须 */
        private String cookie = "";
        private List<String> hostAllowlist = new ArrayList<>();
        /**
         * 知识库 bookId。留空时按 namespace 自动解析：
         * mine/user_books 扫描 → 书籍页 HTML 兜底。
         */
        private String bookId = "";
        /** 知识库命名空间（group/bookSlug），用作 sourceSpace */
        private String namespace = "";
        /**
         * 只同步该 TITLE 节点下的子树（catalog uuid）；为空表示整库。
         * 例：新能源 = PadZwS2rag4GaVJw
         */
        private String tocRootUuid = "";
        private Duration connectTimeout = Duration.ofSeconds(3);
        private Duration readTimeout = Duration.ofSeconds(20);
        /** 单次同步最多处理的文档数 */
        private int maxDocsPerSync = 200;
        /** 单篇 Markdown 字符上限，超出记跳过 */
        private int maxDocChars = 5_000_000;
        /** 相邻两次正文请求之间的间隔，避免触发语雀限流 */
        private int requestIntervalMs = 200;
        /** 单篇失败时是否中断整批 */
        private boolean failFast = false;
        /** 同一 namespace 同时只允许一轮同步 */
        private Duration syncLockTtl = Duration.ofMinutes(30);
        /** 导入文档的默认模块；为空表示不设置 */
        private Long defaultModuleId;
        /** 导入文档的密级：public / internal / confidential */
        private String defaultSensitivity = "internal";
        /** 省份分组标题 → moduleId，可选；未命中时用 defaultModuleId */
        private Map<String, Long> moduleMap = new LinkedHashMap<>();
        private AutoSync autoSync = new AutoSync();

        /**
         * 定时增量同步。默认关闭：先手动跑通、确认切块与检索质量，再开自动。
         */
        @Data
        public static class AutoSync {
            private boolean enabled = false;
            private Duration interval = Duration.ofHours(6);
            private Duration initialDelay = Duration.ofMinutes(1);
        }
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
