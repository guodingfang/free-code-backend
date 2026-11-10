package com.free.ai.client.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * free-ai → free-knowledge 的指标解析客户端。
 * <p>
 * 调用 {@code POST /internal/knowledge/metrics/resolve}：按 code 列表或关键词返回 active 指标，
 * 只带定义、单位、粒度与绑定的数据源 code，不带数据源契约（契约由 free-page 单独提供）。
 * 未配置、不可达、返回业务错误时一律降级为空列表，不阻塞规划 / 生成。
 */
@Slf4j
@Component
public class MetricsClient {

    private static final String RESOLVE_PATH = "/internal/knowledge/metrics/resolve";
    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";

    private final RestTemplate knowledgeRetrieveRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;

    public MetricsClient(@Qualifier("knowledgeRetrieveRestTemplate") RestTemplate knowledgeRetrieveRestTemplate,
                         AiJson aiJson,
                         AiProperties properties) {
        this.knowledgeRetrieveRestTemplate = knowledgeRetrieveRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
    }

    /**
     * 按 code 列表或关键词解析指标。任何失败都返回 {@code available=false} 的空结果。
     */
    public ResolveResult resolve(List<String> codes, String query, Long moduleId, int limit) {
        AiProperties.Knowledge config = properties.getKnowledge();
        if (config == null || !config.isEnabled()) {
            return ResolveResult.unavailable("知识域未启用");
        }
        String serviceId = config.getServiceId() == null ? "" : config.getServiceId().trim();
        if (!serviceId.matches(SERVICE_ID_PATTERN)) {
            return ResolveResult.unavailable("知识域未配置");
        }
        if (!StringUtils.hasText(config.getInternalToken())) {
            return ResolveResult.unavailable("未配置内部凭证");
        }
        ResolveResult result = request(codes, query, moduleId, limit,
                serviceId, config.getInternalToken());
        // query 没命中时，回退到 module / 最近 active 指标，避免 Plan 完全没有指标可用
        if (result.available() && result.isEmpty() && StringUtils.hasText(query)) {
            ResolveResult fallback = request(null, null, moduleId, limit,
                    serviceId, config.getInternalToken());
            if (fallback.available() && !fallback.isEmpty()) {
                return fallback;
            }
            if (moduleId != null) {
                fallback = request(null, null, null, limit,
                        serviceId, config.getInternalToken());
                if (fallback.available() && !fallback.isEmpty()) {
                    return fallback;
                }
            }
        }
        return result;
    }

    private ResolveResult request(List<String> codes, String query, Long moduleId, int limit,
                                  String serviceId, String token) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (codes != null && !codes.isEmpty()) {
            body.put("codes", codes);
        }
        if (StringUtils.hasText(query)) {
            body.put("query", query.trim());
        }
        if (moduleId != null) {
            body.put("moduleId", moduleId);
        }
        body.put("limit", Math.max(1, limit));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Internal-Token", token);
        try {
            String response = knowledgeRetrieveRestTemplate.postForObject(
                    "http://" + serviceId + RESOLVE_PATH,
                    new HttpEntity<>(body, headers),
                    String.class);
            return parse(response);
        } catch (Exception e) {
            log.debug("指标解析失败，本次不注入指标: service={}, error={}", serviceId, e.getMessage());
            return ResolveResult.unavailable("指标解析不可用");
        }
    }

    private ResolveResult parse(String response) {
        if (!StringUtils.hasText(response)) {
            return ResolveResult.unavailable("指标解析返回空响应");
        }
        JsonNode root = aiJson.tryRead(response);
        if (root == null || root.path("code").asInt(-1) != 0) {
            return ResolveResult.unavailable("指标解析返回业务错误");
        }
        JsonNode data = root.path("data");
        if (!data.isArray()) {
            return ResolveResult.available(List.of());
        }
        List<MetricDef> metrics = new ArrayList<>();
        for (JsonNode item : data) {
            String code = text(item, "code");
            if (!StringUtils.hasText(code)) {
                continue;
            }
            List<String> dataSourceCodes = new ArrayList<>();
            JsonNode dataSources = item.path("dataSourceCodes");
            if (dataSources.isArray()) {
                for (JsonNode codeNode : dataSources) {
                    if (codeNode.isTextual() && StringUtils.hasText(codeNode.asText())) {
                        dataSourceCodes.add(codeNode.asText());
                    }
                }
            }
            List<String> dimensions = new ArrayList<>();
            JsonNode dimensionNode = item.path("dimensions");
            if (dimensionNode.isArray()) {
                for (JsonNode dimension : dimensionNode) {
                    if (dimension.isTextual() && StringUtils.hasText(dimension.asText())) {
                        dimensions.add(dimension.asText());
                    }
                }
            }
            metrics.add(new MetricDef(code, text(item, "name"), text(item, "definition"),
                    text(item, "unit"), text(item, "calcMode"), text(item, "granularity"),
                    dimensions, dataSourceCodes));
        }
        return ResolveResult.available(metrics);
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isValueNode() ? value.asText() : null;
    }

    public record MetricDef(String code, String name, String definition, String unit,
                            String calcMode, String granularity,
                            List<String> dimensions, List<String> dataSourceCodes) {
    }

    public record ResolveResult(boolean available, List<MetricDef> metrics, String message) {

        public static ResolveResult available(List<MetricDef> metrics) {
            return new ResolveResult(true, List.copyOf(metrics), null);
        }

        public static ResolveResult unavailable(String message) {
            return new ResolveResult(false, List.of(), message);
        }

        public boolean isEmpty() {
            return metrics == null || metrics.isEmpty();
        }
    }
}
