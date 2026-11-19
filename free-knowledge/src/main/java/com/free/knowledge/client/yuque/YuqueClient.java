package com.free.knowledge.client.yuque;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.config.KnowledgeProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 语雀只读客户端（Cookie 认证，走网页接口）。
 * <p>
 * 为什么不用 OpenAPI：企业语雀未开通开放平台时，个人 Token 会返回
 * {@code Unpaid organization not allow to access open api}。网页接口配合浏览器 Cookie
 * 是唯一可用路径，代价是 Cookie 等同于登录凭证。
 * <p>
 * 安全约束（与 {@code ConfluenceClient} 一致）：
 * <ul>
 *   <li>base-url / cookie 只来自配置，绝不接受请求传入，也不写日志；</li>
 *   <li>host 必须在 allowlist 内，3xx 不跟随（登录失效时语雀会重定向到登录页）；</li>
 *   <li>上游错误只截断 200 字符返回，不透传响应体；</li>
 *   <li>异常消息里不出现 Cookie。</li>
 * </ul>
 */
@Slf4j
@Component
public class YuqueClient {

    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");

    /** 书籍页里内嵌的初始状态是 URL 编码的 JSON：%22book%22%3A%7B%22id%22%3A44706074 */
    private static final Pattern BOOK_ID_IN_HTML =
            Pattern.compile("%22book%22%3A%7B%22id%22%3A(\\d{1,19})");
    /** 兜底：未编码的 JSON 形态 "book":{"id":123} */
    private static final Pattern BOOK_ID_IN_RAW_JSON =
            Pattern.compile("\"book\"\\s*:\\s*\\{\\s*\"id\"\\s*:\\s*(\\d{1,19})");

    private static final Pattern NAMESPACE =
            Pattern.compile("[A-Za-z0-9_~.-]{1,64}/[A-Za-z0-9_~.-]{1,64}");
    private static final Pattern SLUG = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36";

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final KnowledgeProperties properties;

    public YuqueClient(@Qualifier("yuqueRestTemplate") RestTemplate restTemplate,
                       ObjectMapper objectMapper,
                       KnowledgeProperties properties) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * 只读探测：不抛异常、不发起任何上游请求、不返回 Cookie。
     * 供前端在展示导入 / 同步入口前判断可用性。
     */
    public YuqueStatus status() {
        KnowledgeProperties.Yuque yuque = properties.getYuque();
        String baseUrl = baseUrl();
        String host = null;
        String invalidReason = null;
        if (!baseUrl.isBlank()) {
            try {
                URI uri = URI.create(baseUrl);
                if (uri.getScheme() == null
                        || !ALLOWED_SCHEMES.contains(uri.getScheme().toLowerCase(Locale.ROOT))
                        || uri.getUserInfo() != null) {
                    invalidReason = "语雀 base-url 配置不合法";
                } else {
                    host = uri.getHost();
                }
            } catch (IllegalArgumentException e) {
                invalidReason = "语雀 base-url 配置不合法";
            }
        }
        List<String> allowed = allowlist();
        String reason = null;
        if (!yuque.isEnabled()) {
            reason = "语雀未启用";
        } else if (baseUrl.isBlank()) {
            reason = "语雀未配置 base-url";
        } else if (isBlank(yuque.getCookie())) {
            reason = "语雀未配置 cookie";
        } else if (invalidReason != null) {
            reason = invalidReason;
        } else if (host == null || host.isBlank()) {
            reason = "语雀 base-url 缺少 host";
        } else if (allowed.isEmpty()) {
            reason = "语雀未配置 host-allowlist（启用时必须显式配置）";
        } else if (!allowed.contains(host.toLowerCase(Locale.ROOT))) {
            reason = "语雀 base-url host 不在白名单内";
        }
        return new YuqueStatus(yuque.isEnabled(), reason == null, reason, host, allowed);
    }

    /** 校验可用性；未启用 / 未配置 / 白名单不匹配时抛 1203。错误文案不含 Cookie。 */
    public void requireConfigured() {
        YuqueStatus status = status();
        if (!status.configured()) {
            throw new BusinessException(ResultCode.YUQUE_UNAVAILABLE, status.reason());
        }
    }

    /**
     * 解析目标知识库的 bookId 与 namespace。
     * <p>
     * 三级兜底（顺序即可靠性）：
     * <ol>
     *   <li>配置 {@code knowledge.yuque.book-id}；</li>
     *   <li>{@code /api/mine/user_books} 扫描——只覆盖「我加入的团队库」，跨团队库会漏；</li>
     *   <li>书籍页 HTML 里的初始状态——覆盖任意有读权限的库，是跨团队场景的实际可用路径。</li>
     * </ol>
     */
    public BookRef resolveBookId() {
        return resolveBookId(properties.getYuque().getNamespace());
    }

    /**
     * 按指定 namespace 解析 bookId（用于 {@code docUrl} 指向其它库的场景）。
     */
    public BookRef resolveBookId(String namespace) {
        if (isBlank(namespace)) {
            throw new BusinessException(ResultCode.YUQUE_UNAVAILABLE, "语雀未配置 namespace（如 group/bookSlug）");
        }
        String trimmed = namespace.trim();
        if (!NAMESPACE.matcher(trimmed).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "语雀 namespace 格式不合法：" + trimmed);
        }

        String configured = properties.getYuque().getBookId();
        // 显式配置的 book-id 只对配置的 namespace 生效；否则会把别的库解析成同一个 bookId
        if (!isBlank(configured) && trimmed.equals(
                isBlank(properties.getYuque().getNamespace()) ? "" : properties.getYuque().getNamespace().trim())) {
            try {
                return new BookRef(Long.parseLong(configured.trim()), trimmed, "config");
            } catch (NumberFormatException e) {
                throw new BusinessException(ResultCode.YUQUE_UNAVAILABLE,
                        "语雀 book-id 配置不是数字");
            }
        }

        Long byScan = findBookIdByUserBooks(trimmed);
        if (byScan != null) {
            return new BookRef(byScan, trimmed, "user_books");
        }
        Long byPage = findBookIdByBookPage(trimmed);
        if (byPage != null) {
            return new BookRef(byPage, trimmed, "book_page");
        }
        throw new BusinessException(ResultCode.YUQUE_UNAVAILABLE,
                "无法解析语雀 bookId：namespace " + trimmed
                        + " 不在「我的团队库」中，且书籍页未能取到 id。"
                        + "请显式配置 knowledge.yuque.book-id。");
    }

    /** 目录树：GET /api/catalog_nodes?book_id=，返回平铺列表（靠 level 截子树） */
    public List<CatalogNode> listCatalog(long bookId) {
        JsonNode data = getJsonData(baseUrl() + "/api/catalog_nodes?book_id=" + bookId,
                "语雀目录");
        List<CatalogNode> nodes = new ArrayList<>();
        for (JsonNode item : data) {
            String type = item.path("type").asText("");
            String title = item.path("title").asText("");
            String uuid = item.path("uuid").asText("");
            if (uuid.isBlank()) {
                continue;
            }
            nodes.add(new CatalogNode(
                    type,
                    title,
                    uuid,
                    item.path("url").asText(""),
                    item.path("level").asInt(0)));
        }
        return nodes;
    }

    /** 文档清单：GET /api/docs?book_id=，只取元数据（不含正文） */
    public List<DocSummary> listDocs(long bookId) {
        JsonNode data = getJsonData(baseUrl() + "/api/docs?book_id=" + bookId,
                "语雀文档列表");
        List<DocSummary> docs = new ArrayList<>();
        for (JsonNode item : data) {
            String slug = item.path("slug").asText("");
            long id = item.path("id").asLong(0);
            if (slug.isBlank() || id <= 0) {
                continue;
            }
            docs.add(new DocSummary(
                    String.valueOf(id),
                    slug,
                    item.path("title").asText(""),
                    item.path("format").asText(""),
                    item.path("word_count").asInt(0),
                    item.path("content_updated_at").asText("")));
        }
        return docs;
    }

    /**
     * 正文：GET /{group}/{bookSlug}/{docSlug}/markdown。
     * <p>
     * 只有 {@code format=lake} 的普通文档能导出 Markdown；数据表 / 电子表格 /
     * 白板返回 404，这里以 {@code notMarkdown=true} 返回，由调用方记为跳过而不是失败。
     */
    public MarkdownResult fetchMarkdown(String namespace, String slug) {
        if (isBlank(namespace) || !NAMESPACE.matcher(namespace.trim()).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "语雀 namespace 格式不合法");
        }
        if (isBlank(slug) || !SLUG.matcher(slug.trim()).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "语雀文档 slug 格式不合法");
        }
        String url = baseUrl() + "/" + namespace.trim() + "/" + slug.trim()
                + "/markdown?attachment=true&latexcode=false&anchor=false&linebreak=false";
        int maxChars = properties.getYuque().getMaxDocChars();
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    URI.create(url), HttpMethod.GET, entity("text/plain,*/*"), String.class);
            String body = response.getBody();
            if (body == null || body.isBlank()) {
                return MarkdownResult.emptyBody("语雀文档正文为空（纯画板或未填写内容）");
            }
            if (maxChars > 0 && body.length() > maxChars) {
                return MarkdownResult.failure(0, "语雀文档正文超过上限 " + maxChars + " 字符");
            }
            return MarkdownResult.success(body);
        } catch (HttpStatusCodeException e) {
            int code = e.getStatusCode().value();
            if (code == 404) {
                return MarkdownResult.notMarkdown("该文档无法导出 Markdown（数据表 / 电子表格 / 白板）");
            }
            return MarkdownResult.failure(code, "语雀返回 " + code);
        } catch (ResourceAccessException e) {
            return MarkdownResult.failure(0, "语雀请求失败（网络或超时）");
        } catch (RestClientException e) {
            return MarkdownResult.failure(0, "语雀请求失败");
        }
    }

    /**
     * 从语雀文档链接解析出 namespace 与 slug。
     * <p>
     * 支持 {@code https://{host}/{group}/{bookSlug}/{docSlug}}，可带查询串与锚点。
     * 与 Confluence 的 {@code pageUrl} 同构：host 必须命中 allowlist，否则 1001，
     * 避免把请求带到非白名单主机。
     *
     * @throws BusinessException URL 不合法 / host 不在白名单 / 路径段不足
     */
    public DocUrl parseDocUrl(String docUrl) {
        if (isBlank(docUrl)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "docUrl 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(docUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "docUrl 格式不合法");
        }
        if (uri.getScheme() == null
                || !ALLOWED_SCHEMES.contains(uri.getScheme().toLowerCase(Locale.ROOT))
                || uri.getHost() == null
                || uri.getUserInfo() != null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "docUrl 必须是 http(s) 地址");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        List<String> allowed = allowlist();
        if (allowed.isEmpty() || !allowed.contains(host)) {
            String allowText = allowed.isEmpty() ? "未配置" : String.join(", ", allowed);
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "docUrl 的域名 " + host + " 不在语雀白名单（host-allowlist）内，允许的域名：" + allowText);
        }
        String path = uri.getPath() == null ? "" : uri.getPath();
        // 去掉首尾斜杠后按段解析；语雀文档固定三段：group / book / doc
        String[] segments = path.replaceAll("^/+|/+$", "").split("/");
        if (segments.length < 3) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "无法从 docUrl 解析文档：请使用 https://" + host
                            + "/{知识库分组}/{知识库}/{文档slug} 格式，"
                            + "或直接填写 slug / docId");
        }
        String namespace = segments[0] + "/" + segments[1];
        String slug = segments[2];
        if (!NAMESPACE.matcher(namespace).matches() || !SLUG.matcher(slug).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "docUrl 中的命名空间或文档 slug 格式不合法：" + namespace + " / " + slug);
        }
        return new DocUrl(namespace, slug);
    }

    // ---------------------------------------------------------------- bookId 解析

    private Long findBookIdByUserBooks(String namespace) {
        String bookSlug = namespace.substring(namespace.indexOf('/') + 1);
        for (String userType : List.of("Group", "User")) {
            try {
                JsonNode data = getJsonData(
                        baseUrl() + "/api/mine/user_books?user_type=" + userType,
                        "语雀知识库列表");
                for (JsonNode item : data) {
                    if (!bookSlug.equals(item.path("slug").asText(""))) {
                        continue;
                    }
                    long id = item.path("id").asLong(0);
                    if (id <= 0) {
                        continue;
                    }
                    // 优先精确匹配 namespace，其次接受唯一命中
                    String itemNamespace = item.path("namespace").asText("");
                    if (namespace.equals(itemNamespace) || itemNamespace.isBlank()
                            || namespace.equals(item.path("user").path("login").asText("")
                            + "/" + item.path("slug").asText(""))) {
                        return id;
                    }
                }
            } catch (BusinessException e) {
                log.debug("语雀 user_books 解析 bookId 未命中: {}", e.getMessage());
            }
        }
        return null;
    }

    private Long findBookIdByBookPage(String namespace) {
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    URI.create(baseUrl() + "/" + namespace), HttpMethod.GET,
                    entity("text/html"), String.class);
            String html = response.getBody();
            if (html == null || html.isEmpty()) {
                return null;
            }
            Matcher encoded = BOOK_ID_IN_HTML.matcher(html);
            if (encoded.find()) {
                return Long.parseLong(encoded.group(1));
            }
            Matcher raw = BOOK_ID_IN_RAW_JSON.matcher(html);
            if (raw.find()) {
                return Long.parseLong(raw.group(1));
            }
            return null;
        } catch (HttpStatusCodeException e) {
            log.debug("语雀书籍页返回 {}，无法兜底解析 bookId", e.getStatusCode().value());
            return null;
        } catch (RestClientException e) {
            log.debug("语雀书籍页请求失败，无法兜底解析 bookId");
            return null;
        }
    }

    // ---------------------------------------------------------------- 内部

    private JsonNode getJsonData(String url, String what) {
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    URI.create(url), HttpMethod.GET, entity("application/json"), String.class);
            String body = response.getBody();
            if (body == null || body.isBlank()) {
                throw new BusinessException(ResultCode.YUQUE_UPSTREAM, what + "返回空响应");
            }
            JsonNode root = objectMapper.readTree(body);
            // 登录态失效时语雀会返回 200 + HTML 登录页，这里会被当成解析失败
            JsonNode data = root.path("data");
            if (data.isMissingNode() || data.isNull()) {
                throw new BusinessException(ResultCode.YUQUE_UPSTREAM,
                        what + "响应缺少 data（Cookie 可能已过期）");
            }
            if (!data.isArray()) {
                throw new BusinessException(ResultCode.YUQUE_UPSTREAM, what + "响应格式异常");
            }
            return data;
        } catch (HttpStatusCodeException e) {
            int code = e.getStatusCode().value();
            if (code == 401 || code == 403) {
                throw new BusinessException(ResultCode.YUQUE_UNAVAILABLE,
                        "语雀认证失败（HTTP " + code + "）：Cookie 可能已过期，请更新配置");
            }
            throw new BusinessException(ResultCode.YUQUE_UPSTREAM, what + "请求失败（HTTP " + code + "）");
        } catch (ResourceAccessException e) {
            throw new BusinessException(ResultCode.YUQUE_UPSTREAM, what + "请求失败（网络或超时）");
        } catch (RestClientException e) {
            throw new BusinessException(ResultCode.YUQUE_UPSTREAM, what + "请求失败");
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ResultCode.YUQUE_UPSTREAM, what + "响应解析失败");
        }
    }

    private HttpEntity<Void> entity(String accept) {
        KnowledgeProperties.Yuque yuque = properties.getYuque();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(parseAccept(accept));
        headers.set(HttpHeaders.COOKIE, yuque.getCookie());
        headers.set(HttpHeaders.USER_AGENT, USER_AGENT);
        headers.set(HttpHeaders.REFERER, baseUrl() + "/");
        headers.set("X-Requested-With", "XMLHttpRequest");
        String csrf = csrfToken(yuque.getCookie());
        if (!csrf.isBlank()) {
            headers.set("X-CSRF-TOKEN", csrf);
        }
        return new HttpEntity<>(headers);
    }

    private List<MediaType> parseAccept(String accept) {
        List<MediaType> types = new ArrayList<>();
        for (String part : accept.split(",")) {
            String value = part.trim();
            if (value.isEmpty()) {
                continue;
            }
            try {
                types.add(MediaType.parseMediaType(value));
            } catch (IllegalArgumentException ignored) {
                // 忽略无法解析的 Accept 片段
            }
        }
        return types.isEmpty() ? List.of(MediaType.ALL) : types;
    }

    /** 语雀写操作依赖 yuque_ctoken 作为 CSRF；读接口带上无副作用 */
    private String csrfToken(String cookie) {
        if (cookie == null) {
            return "";
        }
        Matcher matcher = Pattern.compile("yuque_ctoken=([^;]+)").matcher(cookie);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private String baseUrl() {
        String value = properties.getYuque().getBaseUrl();
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private List<String> allowlist() {
        List<String> result = new ArrayList<>();
        List<String> configured = properties.getYuque().getHostAllowlist();
        if (configured == null) {
            return result;
        }
        for (String raw : configured) {
            if (raw == null) {
                continue;
            }
            for (String part : raw.split(",")) {
                String host = normalizeHost(part);
                if (!host.isEmpty() && !result.contains(host)) {
                    result.add(host);
                }
            }
        }
        return result;
    }

    private String normalizeHost(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.contains("://")) {
            try {
                URI uri = URI.create(trimmed);
                return uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            } catch (IllegalArgumentException e) {
                return "";
            }
        }
        String host = trimmed;
        int colon = host.indexOf(':');
        if (colon > 0) {
            host = host.substring(0, colon);
        }
        return host.toLowerCase(Locale.ROOT);
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** 编码查询参数，供需要拼接 title 等自由文本时使用 */
    String encodeQuery(String value) {
        return UriUtils.encodeQueryParam(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    public record YuqueStatus(boolean enabled, boolean configured, String reason,
                              String baseUrlHost, List<String> allowedHosts) {
    }

    /** @param source 命中来源：config / user_books / book_page，便于排查 */
    public record BookRef(long bookId, String namespace, String source) {
    }

    /** 从语雀文档链接解析出的定位信息 */
    public record DocUrl(String namespace, String slug) {
    }

    /** @param slug 目录节点的 url 字段，即文档 slug；TITLE 节点为空 */
    public record CatalogNode(String type, String title, String uuid, String slug, int level) {

        public boolean isDocument() {
            return "DOC".equalsIgnoreCase(type);
        }

        public boolean isTitle() {
            return "TITLE".equalsIgnoreCase(type);
        }
    }

    public record DocSummary(String docId, String slug, String title, String format,
                             int wordCount, String contentUpdatedAt) {

        /** 只有普通文档能导出 Markdown；lakesheet / laketable / lakeboard 不行 */
        public boolean isMarkdownExportable() {
            return format == null || format.isBlank() || "lake".equalsIgnoreCase(format.trim());
        }
    }

    /**
     * 正文拉取结果。
     * <p>
     * 三种「拿不到正文」必须区分开，否则调用方无法判断该重试还是该跳过：
     * <ul>
     *   <li>{@code notMarkdown=true}：格式是数据表 / 电子表格 / 白板，接口 404，永远拿不到；</li>
     *   <li>{@code emptyContent=true}：接口 200 但正文为空（纯画板文档、空文档），重试也没用；</li>
     *   <li>两者都为 false 且 {@code success=false}：真正的上游故障（超时、5xx、超限），可以重试。</li>
     * </ul>
     */
    public record MarkdownResult(boolean success, String markdown, boolean notMarkdown,
                                 boolean emptyContent, int statusCode, String error) {

        public static MarkdownResult success(String markdown) {
            return new MarkdownResult(true, markdown, false, false, 200, null);
        }

        public static MarkdownResult notMarkdown(String reason) {
            return new MarkdownResult(false, null, true, false, 404, truncate(reason));
        }

        /**
         * 接口成功但正文为空：语雀里常见于「只有一张画板」或未填内容的占位文档。
         * 不是故障，同步时应记为跳过。
         */
        public static MarkdownResult emptyBody(String reason) {
            return new MarkdownResult(false, null, false, true, 200, truncate(reason));
        }

        public static MarkdownResult failure(int statusCode, String error) {
            return new MarkdownResult(false, null, false, false, statusCode, truncate(error));
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return "语雀请求失败";
        }
        String clean = value.replaceAll("\\s+", " ").trim();
        return clean.length() > 200 ? clean.substring(0, 200) : clean;
    }
}
