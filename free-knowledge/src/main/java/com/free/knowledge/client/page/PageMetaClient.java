package com.free.knowledge.client.page;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 只读调用 free-page 的已发布页面接口。
 * <p>
 * 超时与失败一律降级为 {@code null}：页面索引是派生数据，不能因为 free-page 抖动
 * 阻塞知识域的其他操作。调用方决定是报错还是跳过。
 * <p>
 * 注意：这里不带任何凭据；{@code /api/pages/published} 在网关是匿名接口，
 * 服务间直连（lb://free-page）不经过网关鉴权，也不需要 JWT。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PageMetaClient {

    private static final String PAGE_SERVICE = "http://free-page";

    private final RestTemplate loadBalancedRestTemplate;
    private final ObjectMapper objectMapper;

    /**
     * @param env dev / test / pre / prod，为空按 prod
     */
    public FetchedPage fetchPublished(Long pageId, String env) {
        return resolvePublished(pageId, env).value();
    }

    /**
     * 与 {@link #fetchPublished} 相同，但保留失败原因：
     * 业务错误 / 空 page 视为 {@code NOT_FOUND}（页面不存在或未部署到该环境），
     * 网络与解析异常视为 {@code UNAVAILABLE}（free-page 抖动）。关联列表据此把
     * 「已删除」和「暂时查不到」分开，避免服务抖动时把有效关联显示成失效。
     */
    public MetaResolution<FetchedPage> resolvePublished(Long pageId, String env) {
        if (pageId == null) {
            return MetaResolution.notFound();
        }
        String url = UriComponentsBuilder
                .fromHttpUrl(PAGE_SERVICE + "/api/pages/published")
                .queryParam("id", pageId)
                .queryParam("env", env == null || env.isBlank() ? "prod" : env)
                .encode()
                .toUriString();
        try {
            String body = loadBalancedRestTemplate.getForObject(url, String.class);
            if (body == null || body.isBlank()) {
                return MetaResolution.unavailable();
            }
            JsonNode root = objectMapper.readTree(body);
            if (root.path("code").asInt(-1) != 0) {
                log.debug("free-page published returned business error: pageId={}, code={}, message={}",
                        pageId, root.path("code").asInt(-1), root.path("message").asText(""));
                return MetaResolution.notFound();
            }
            JsonNode page = root.path("data").path("page");
            if (!page.isObject()) {
                return MetaResolution.notFound();
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> schema = objectMapper.convertValue(page, LinkedHashMap.class);
            return MetaResolution.ok(new FetchedPage(schema,
                    textOrNull(page.get("pageName")),
                    longOrNull(page.get("moduleId")),
                    intOrNull(page.get("version"))));
        } catch (RestClientException e) {
            log.warn("free-page published 调用失败: pageId={}, error={}", pageId, e.getMessage());
            return MetaResolution.unavailable();
        } catch (Exception e) {
            log.warn("free-page published 响应解析失败: pageId={}, error={}", pageId, e.getMessage());
            return MetaResolution.unavailable();
        }
    }

    private String textOrNull(JsonNode node) {
        return node == null || node.isNull() || !node.isValueNode() ? null : node.asText();
    }

    private Long longOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        if (node.isTextual()) {
            try {
                return Long.parseLong(node.asText().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Integer intOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asInt();
        }
        if (node.isTextual()) {
            try {
                return Integer.parseInt(node.asText().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public record FetchedPage(Map<String, Object> schema, String pageName, Long moduleId, Integer version) {
    }
}
