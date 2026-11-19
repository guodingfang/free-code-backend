package com.free.knowledge.client.confluence;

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
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Confluence REST 只读客户端。
 * <p>
 * 安全约束：
 * <ul>
 *   <li>base-url / token 只来自配置，绝不接受请求传入，也不写日志；</li>
 *   <li>pageUrl 只用于提取 pageId，实际请求永远打到配置的 base-url；</li>
 *   <li>host 必须在 allowlist 内，pageId 必须是纯数字，3xx 不跟随；</li>
 *   <li>{@code _links.next} 必须同源且路径以 /rest/api/content 开头。</li>
 * </ul>
 * 网络 / HTTP / 解析失败返回失败结果，不把上游响应体透传给调用方。
 */
@Slf4j
@Component
public class ConfluenceClient {

    private static final Pattern PAGE_ID = Pattern.compile("\\d{1,32}");
    private static final Pattern PAGE_PATH = Pattern.compile("/pages/(\\d+)(?:/|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPACE_KEY = Pattern.compile("[A-Za-z0-9_~.-]{1,64}");
    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");
    private static final String CONTENT_PATH = "/rest/api/content";

    /** 已知的「非 Confluence」文档平台：给出明确原因和替代方案，而不是笼统的白名单/解析失败。 */
    private static final Map<String, String> UNSUPPORTED_DOC_PLATFORMS = unsupportedPlatforms();

    /** 已有原生数据源接入的平台：提示改用对应接口，而不是让用户导出再上传 */
    private static final Map<String, String> NATIVE_SOURCE_HINTS = nativeSourceHints();

    private static Map<String, String> nativeSourceHints() {
        Map<String, String> hints = new LinkedHashMap<>();
        hints.put("yuque.com", "/api/knowledge/documents/yuque/import（单篇）"
                + " 或 /api/knowledge/documents/yuque/sync（子树同步）");
        return Map.copyOf(hints);
    }

    private static Map<String, String> unsupportedPlatforms() {
        Map<String, String> platforms = new LinkedHashMap<>();
        platforms.put("yuque.com", "语雀");
        platforms.put("feishu.cn", "飞书");
        platforms.put("larksuite.com", "飞书");
        platforms.put("notion.so", "Notion");
        platforms.put("notion.site", "Notion");
        platforms.put("docs.qq.com", "腾讯文档");
        platforms.put("shimo.im", "石墨文档");
        platforms.put("kdocs.cn", "金山文档");
        platforms.put("wps.cn", "WPS 文档");
        return Map.copyOf(platforms);
    }

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final KnowledgeProperties properties;

    public ConfluenceClient(@Qualifier("confluenceRestTemplate") RestTemplate restTemplate,
                            ObjectMapper objectMapper,
                            KnowledgeProperties properties) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * 校验 Confluence 是否可用；未启用 / 未配置 / 白名单不包含 base host 时抛 1201。
     * 错误文案不含 token。
     */
    public void requireConfigured() {
        ConfluenceStatus status = status();
        if (!status.configured()) {
            throw new BusinessException(ResultCode.CONFLUENCE_UNAVAILABLE, status.reason());
        }
    }

    /**
     * 只读探测：不抛异常，供前端在打开导入 / 同步入口前判断可用性。
     * 不返回 token，也不发起任何上游请求。
     */
    public ConfluenceStatus status() {
        KnowledgeProperties.Confluence confluence = properties.getConfluence();
        String baseUrl = baseUrl();
        String host = null;
        String invalidReason = null;
        if (!baseUrl.isBlank()) {
            try {
                URI uri = URI.create(baseUrl);
                if (uri.getScheme() == null
                        || !ALLOWED_SCHEMES.contains(uri.getScheme().toLowerCase(Locale.ROOT))
                        || uri.getUserInfo() != null) {
                    invalidReason = "Confluence base-url 配置不合法";
                } else {
                    host = uri.getHost();
                }
            } catch (IllegalArgumentException e) {
                invalidReason = "Confluence base-url 配置不合法";
            }
        }
        List<String> allowed = allowlist();
        String reason = null;
        if (!confluence.isEnabled()) {
            reason = "Confluence 未启用";
        } else if (baseUrl.isBlank()) {
            reason = "Confluence 未配置 base-url";
        } else if (isBlank(confluence.getToken())) {
            reason = "Confluence 未配置 token";
        } else if (invalidReason != null) {
            reason = invalidReason;
        } else if (host == null || host.isBlank()) {
            reason = "Confluence base-url 缺少 host";
        } else if (allowed.isEmpty()) {
            reason = "Confluence 未配置 host-allowlist（启用时必须显式配置）";
        } else if (!allowed.contains(host.toLowerCase(Locale.ROOT))) {
            reason = "Confluence base-url host 不在白名单内";
        }
        return new ConfluenceStatus(confluence.isEnabled(), reason == null, reason, host, allowed);
    }

    /**
     * 已知的「非 Confluence」文档平台：给出明确原因和替代方案，而不是笼统的白名单/解析失败。
     * <p>只做识别，不发起任何请求；URL 不合法时交给 {@link #extractPageId(String)} 报错。
     */
    public void rejectUnsupportedSource(String pageUrl) {
        if (isBlank(pageUrl)) {
            return;
        }
        URI uri;
        try {
            uri = URI.create(pageUrl.trim());
        } catch (IllegalArgumentException e) {
            return;
        }
        String host = uri.getHost();
        if (host == null) {
            return;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> entry : UNSUPPORTED_DOC_PLATFORMS.entrySet()) {
            String domain = entry.getKey();
            if (normalized.equals(domain) || normalized.endsWith("." + domain)) {
                String nativeHint = NATIVE_SOURCE_HINTS.get(domain);
                if (nativeHint != null) {
                    throw new BusinessException(ResultCode.PARAM_ERROR,
                            "该链接是" + entry.getValue() + "文档（" + normalized
                                    + "），当前接口仅支持 Confluence 页面。"
                                    + "请改用 " + nativeHint + "。");
                }
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "该链接是" + entry.getValue() + "文档（" + normalized
                                + "），当前接口仅支持 Confluence 页面。"
                                + "请将文档导出为 Markdown / Word(.docx) / PDF 后，"
                                + "通过 /api/knowledge/documents/upload 上传。");
            }
        }
    }

    /**
     * 从页面 URL 提取 pageId。支持 /pages/{id}/Title 与 ?pageId={id}。
     */
    public String extractPageId(String pageUrl) {
        if (isBlank(pageUrl)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "pageUrl 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(pageUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "pageUrl 格式不合法");
        }
        if (uri.getScheme() == null || !ALLOWED_SCHEMES.contains(uri.getScheme().toLowerCase(Locale.ROOT))
                || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "pageUrl 必须是 http(s) 地址");
        }
        List<String> allowlist = allowlist();
        if (allowlist.isEmpty()
                || !allowlist.contains(uri.getHost().toLowerCase(Locale.ROOT))) {
            String allowed = allowlist.isEmpty()
                    ? "未配置"
                    : String.join(", ", allowlist);
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "pageUrl 的域名 " + uri.getHost().toLowerCase(Locale.ROOT)
                            + " 不在 Confluence 白名单（host-allowlist）内，允许的域名：" + allowed);
        }
        String path = uri.getPath() == null ? "" : uri.getPath();
        Matcher matcher = PAGE_PATH.matcher(path);
        if (matcher.find()) {
            return matcher.group(1);
        }
        String query = uri.getQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0 && "pageId".equalsIgnoreCase(pair.substring(0, eq))) {
                    String value = pair.substring(eq + 1);
                    if (PAGE_ID.matcher(value).matches()) {
                        return value;
                    }
                }
            }
        }
        throw new BusinessException(ResultCode.PARAM_ERROR,
                "无法从 pageUrl 提取 pageId：请使用 https://<confluence 域名>/pages/{id}/标题 "
                        + "或带 ?pageId={id} 的链接，也可以直接填写 pageId");
    }

    public PageFetchResult fetchPage(String pageId) {
        requirePageId(pageId);
        String url = baseUrl() + CONTENT_PATH + "/" + pageId
                + "?expand=body.storage,version,space&status=current";
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    URI.create(url), HttpMethod.GET, authorizedEntity(), String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                return PageFetchResult.failure(response.getStatusCode().value(),
                        "Confluence 返回 " + response.getStatusCode().value());
            }
            JsonNode root = objectMapper.readTree(response.getBody());
            String storage = root.path("body").path("storage").path("value").asText("");
            int maxChars = properties.getConfluence().getMaxPageChars();
            if (maxChars > 0 && storage.length() > maxChars) {
                return PageFetchResult.failure(0, "Confluence 页面正文超过上限 " + maxChars + " 字符");
            }
            ConfluencePage page = new ConfluencePage(
                    defaultIfBlank(root.path("id").asText(""), pageId),
                    defaultIfBlank(root.path("title").asText(""), "Confluence " + pageId),
                    root.path("space").path("key").asText(""),
                    root.path("version").path("number").asInt(0),
                    storage);
            if (storage.isBlank()) {
                return PageFetchResult.failure(0, "Confluence 页面没有正文");
            }
            return PageFetchResult.success(page);
        } catch (HttpStatusCodeException e) {
            return PageFetchResult.failure(e.getStatusCode().value(),
                    "Confluence 返回 " + e.getStatusCode().value());
        } catch (ResourceAccessException e) {
            return PageFetchResult.failure(0, "Confluence 请求失败（网络或超时）");
        } catch (RestClientException e) {
            return PageFetchResult.failure(0, "Confluence 请求失败");
        } catch (Exception e) {
            return PageFetchResult.failure(0, "Confluence 响应解析失败");
        }
    }

    /**
     * 拉取空间内页面列表（只取元数据，不展开 body）。默认从第 0 页开始。
     */
    public PageListResult listPages(String spaceKey, String label, int limit) {
        return listPages(spaceKey, label, limit, 0);
    }

    /**
     * 拉取空间内页面列表。
     *
     * @param start 从空间列表的第几页开始（0 起），用于分页续扫
     */
    public PageListResult listPages(String spaceKey, String label, int limit, int start) {
        validateSpaceKey(spaceKey);
        validateLabel(label);
        if (limit <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "limit 必须大于 0");
        }
        if (start < 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "start 不能小于 0");
        }
        int pageSize = Math.min(Math.max(properties.getConfluence().getPageSize(), 1), 100);
        String baseUrl = baseUrl();
        URI base = URI.create(baseUrl + "/");
        List<ConfluencePageSummary> pages = new ArrayList<>();
        String next = CONTENT_PATH + "?spaceKey=" + urlEncode(spaceKey)
                + "&type=page&status=current&limit=" + pageSize + "&start=" + start
                + "&expand=version,space"
                + (isBlank(label) ? "" : "&label=" + urlEncode(label));
        int guard = 0;
        boolean hasMore = false;
        Integer nextStart = null;
        while (!isBlank(next)) {
            if (++guard > 100) {
                return PageListResult.failure(0, "Confluence 分页次数超过上限");
            }
            URI uri;
            try {
                uri = validateNext(next, base);
            } catch (IllegalArgumentException e) {
                return PageListResult.failure(0, "Confluence 分页链接不合法");
            }
            try {
                ResponseEntity<String> response = restTemplate.exchange(
                        uri, HttpMethod.GET, authorizedEntity(), String.class);
                if (!response.getStatusCode().is2xxSuccessful()) {
                    return PageListResult.failure(response.getStatusCode().value(),
                            "Confluence 返回 " + response.getStatusCode().value());
                }
                JsonNode root = objectMapper.readTree(response.getBody());
                JsonNode results = root.path("results");
                if (!results.isArray()) {
                    return PageListResult.failure(0, "Confluence 响应解析失败");
                }
                String link = itemText(root.path("_links").path("next"));
                boolean unprocessedInResponse = false;
                for (JsonNode item : results) {
                    if (pages.size() >= limit) {
                        unprocessedInResponse = true;
                        break;
                    }
                    String id = item.path("id").asText("");
                    if (id.isBlank()) {
                        continue;
                    }
                    pages.add(new ConfluencePageSummary(
                            id,
                            item.path("title").asText(""),
                            item.path("space").path("key").asText(spaceKey),
                            item.path("version").path("number").asInt(0)));
                }
                if (pages.size() >= limit) {
                    hasMore = unprocessedInResponse || !isBlank(link);
                    if (hasMore) {
                        nextStart = resolveNextStart(link, start, pages.size());
                    }
                    break;
                }
                next = link;
            } catch (HttpStatusCodeException e) {
                return PageListResult.failure(e.getStatusCode().value(),
                        "Confluence 返回 " + e.getStatusCode().value());
            } catch (ResourceAccessException e) {
                return PageListResult.failure(0, "Confluence 请求失败（网络或超时）");
            } catch (RestClientException e) {
                return PageListResult.failure(0, "Confluence 请求失败");
            } catch (Exception e) {
                return PageListResult.failure(0, "Confluence 响应解析失败");
            }
        }
        return PageListResult.success(pages, hasMore, nextStart);
    }

    /**
     * 续扫游标：优先取 {@code _links.next} 里的 start 参数，取不到时按已收集条数推算。
     */
    private Integer resolveNextStart(String link, int start, int collected) {
        if (!isBlank(link)) {
            try {
                String query = URI.create(link).getQuery();
                if (query != null) {
                    for (String pair : query.split("&")) {
                        if (pair.startsWith("start=")) {
                            return Integer.parseInt(pair.substring("start=".length()));
                        }
                    }
                }
            } catch (IllegalArgumentException ignored) {
                // fall through
            }
        }
        return start + collected;
    }

    private URI validateNext(String next, URI base) {
        URI resolved = base.resolve(next);
        if (resolved.getScheme() == null
                || !ALLOWED_SCHEMES.contains(resolved.getScheme().toLowerCase(Locale.ROOT))
                || resolved.getHost() == null
                || !resolved.getHost().equalsIgnoreCase(base.getHost())
                || normalizedPort(resolved) != normalizedPort(base)) {
            throw new IllegalArgumentException("cross-origin next link");
        }
        if (!allowlist().contains(resolved.getHost().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("host not allowed");
        }
        String path = resolved.getPath() == null ? "" : resolved.getPath();
        if (!path.startsWith(CONTENT_PATH)) {
            throw new IllegalArgumentException("unexpected path");
        }
        return resolved;
    }

    private HttpEntity<Void> authorizedEntity() {
        KnowledgeProperties.Confluence confluence = properties.getConfluence();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (!isBlank(confluence.getUsername())) {
            String raw = confluence.getUsername() + ":" + confluence.getToken();
            headers.set(HttpHeaders.AUTHORIZATION, "Basic "
                    + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8)));
        } else {
            headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + confluence.getToken());
        }
        return new HttpEntity<>(headers);
    }

    private String baseUrl() {
        String value = properties.getConfluence().getBaseUrl();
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
        List<String> configured = properties.getConfluence().getHostAllowlist();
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

    private int normalizedPort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private void requirePageId(String pageId) {
        if (pageId == null || !PAGE_ID.matcher(pageId.trim()).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "pageId 必须是纯数字");
        }
    }

    private void validateSpaceKey(String spaceKey) {
        if (spaceKey == null || !SPACE_KEY.matcher(spaceKey).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "spaceKey 不合法");
        }
    }

    private void validateLabel(String label) {
        if (label != null && (label.length() > 255 || label.chars().anyMatch(Character::isISOControl))) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "label 不合法");
        }
    }

    private String urlEncode(String value) {
        return UriUtils.encodeQueryParam(value, StandardCharsets.UTF_8);
    }

    private String itemText(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? null : node.asText(null);
    }

    private String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record ConfluenceStatus(boolean enabled, boolean configured, String reason,
                                   String baseUrlHost, List<String> allowedHosts) {
    }

    public record ConfluencePage(String pageId, String title, String spaceKey, int version,
                                 String storage) {
    }

    public record ConfluencePageSummary(String pageId, String title, String spaceKey, int version) {
    }

    public record PageFetchResult(boolean success, ConfluencePage page, int statusCode, String error) {
        static PageFetchResult success(ConfluencePage page) {
            return new PageFetchResult(true, page, 200, null);
        }

        static PageFetchResult failure(int statusCode, String error) {
            return new PageFetchResult(false, null, statusCode, truncate(error));
        }
    }

    public record PageListResult(boolean success, List<ConfluencePageSummary> pages, boolean hasMore,
                                 int statusCode, String error, Integer nextStart) {
        /** 兼容旧构造（无游标） */
        public PageListResult(boolean success, List<ConfluencePageSummary> pages, boolean hasMore,
                              int statusCode, String error) {
            this(success, pages, hasMore, statusCode, error, null);
        }

        static PageListResult success(List<ConfluencePageSummary> pages, boolean hasMore) {
            return success(pages, hasMore, null);
        }

        static PageListResult success(List<ConfluencePageSummary> pages, boolean hasMore,
                                      Integer nextStart) {
            return new PageListResult(true, List.copyOf(pages), hasMore, 200, null, nextStart);
        }

        static PageListResult failure(int statusCode, String error) {
            return new PageListResult(false, List.of(), false, statusCode, truncate(error), null);
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return "Confluence 请求失败";
        }
        String clean = value.replaceAll("\\s+", " ").trim();
        return clean.length() > 200 ? clean.substring(0, 200) : clean;
    }
}
