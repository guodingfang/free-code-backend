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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * free-ai → free-knowledge 的“参考页面”客户端。
 * <p>
 * 返回已脱敏的页面骨架（API / 字典 / 变量 / 绑定），用于让模型参考同模块已有页面的写法。
 * 任何失败都返回 null，不阻塞生成。
 * <p>
 * 按 moduleId + query + limit 做短 TTL 缓存：同一轮/连续生成不重复拉快照；
 * 空结果单独做负缓存，避免知识域短暂不可用时反复打请求。
 */
@Slf4j
@Component
public class ReferencePageClient {

    private static final String PATH = "/internal/knowledge/pages/reference";
    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";
    private static final int MAX_CACHE_ENTRIES = 256;

    private final RestTemplate knowledgeRetrieveRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public ReferencePageClient(@Qualifier("knowledgeRetrieveRestTemplate") RestTemplate knowledgeRetrieveRestTemplate,
                               AiJson aiJson,
                               AiProperties properties) {
        this.knowledgeRetrieveRestTemplate = knowledgeRetrieveRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
    }

    public JsonNode fetch(String query, Long moduleId, int limit) {
        AiProperties.Knowledge config = properties.getKnowledge();
        if (config == null || !config.isEnabled()) {
            return null;
        }
        String serviceId = config.getServiceId() == null ? "" : config.getServiceId().trim();
        if (!serviceId.matches(SERVICE_ID_PATTERN) || !StringUtils.hasText(config.getInternalToken())) {
            return null;
        }
        int safeLimit = Math.max(1, Math.min(limit, 5));
        String key = key(query, moduleId, safeLimit);
        long now = System.currentTimeMillis();
        CacheEntry hit = cache.get(key);
        if (hit != null && hit.expiresAt() > now) {
            return hit.data();
        }
        if (hit != null) {
            cache.remove(key);
        }

        JsonNode data = fetchRemote(config, serviceId, query, moduleId, safeLimit);
        long ttl = data != null
                ? positiveMillis(config.getCacheTtl(), 5 * 60 * 1000L)
                : positiveMillis(config.getFailureCacheTtl(), 30 * 1000L);
        cache.put(key, new CacheEntry(data, now + ttl));
        cleanup(now);
        return data;
    }

    private JsonNode fetchRemote(AiProperties.Knowledge config, String serviceId,
                                 String query, Long moduleId, int limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (moduleId != null) {
            body.put("moduleId", moduleId);
        }
        if (StringUtils.hasText(query)) {
            body.put("query", query.trim());
        }
        body.put("limit", limit);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Internal-Token", config.getInternalToken());
        try {
            String response = knowledgeRetrieveRestTemplate.postForObject(
                    "http://" + serviceId + PATH,
                    new HttpEntity<>(body, headers),
                    String.class);
            if (!StringUtils.hasText(response)) {
                return null;
            }
            JsonNode root = aiJson.tryRead(response);
            if (root == null || root.path("code").asInt(-1) != 0) {
                return null;
            }
            JsonNode data = root.path("data");
            return data.isArray() && !data.isEmpty() ? data : null;
        } catch (Exception e) {
            log.debug("参考页面拉取失败，本次不注入: service={}, error={}", serviceId, e.getMessage());
            return null;
        }
    }

    private String key(String query, Long moduleId, int limit) {
        return (moduleId == null ? "" : moduleId) + "|" + limit + "|"
                + (query == null ? "" : query.trim());
    }

    private long positiveMillis(java.time.Duration duration, long fallback) {
        if (duration == null) {
            return fallback;
        }
        long value = duration.toMillis();
        return value > 0 ? value : fallback;
    }

    private void cleanup(long now) {
        if (cache.size() <= MAX_CACHE_ENTRIES) {
            return;
        }
        cache.entrySet().removeIf(entry -> entry.getValue().expiresAt() <= now);
    }

    private record CacheEntry(JsonNode data, long expiresAt) {
    }
}
