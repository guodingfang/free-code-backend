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
 * free-ai → free-knowledge 内部检索客户端。
 * <p>
 * 调用 {@code POST /internal/knowledge/retrieve}，必须带 {@code X-Internal-Token}；
 * 未配置凭证、知识域不可达、返回业务错误时一律降级为「无引用」，不阻塞 Plan 与生成。
 * 不复用 LLM WebClient，避免把模型密钥带到知识域。
 */
@Slf4j
@Component
public class KnowledgeClient {

    private static final String RETRIEVE_PATH = "/internal/knowledge/retrieve";
    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";
    private static final int MAX_CHARS_PER_CHUNK = 1200;

    private final RestTemplate knowledgeRetrieveRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;

    public KnowledgeClient(@Qualifier("knowledgeRetrieveRestTemplate") RestTemplate knowledgeRetrieveRestTemplate,
                           AiJson aiJson,
                           AiProperties properties) {
        this.knowledgeRetrieveRestTemplate = knowledgeRetrieveRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
    }

    /**
     * 取知识引用。任何失败都返回 {@code available=false} 的空结果。
     */
    public RetrieveResult retrieve(String query, JsonNode filters) {
        AiProperties.Knowledge config = properties.getKnowledge();
        if (config == null || !config.isEnabled() || !config.isRetrieveEnabled()) {
            return RetrieveResult.unavailable("知识检索未启用");
        }
        if (!StringUtils.hasText(query)) {
            return RetrieveResult.unavailable("检索词为空");
        }
        String serviceId = config.getServiceId() == null ? "" : config.getServiceId().trim();
        if (!serviceId.matches(SERVICE_ID_PATTERN)) {
            log.warn("ai.knowledge.service-id 非法，跳过知识检索: {}", serviceId);
            return RetrieveResult.unavailable("知识检索未配置");
        }
        if (!StringUtils.hasText(config.getInternalToken())) {
            return RetrieveResult.unavailable("未配置知识检索凭证");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("mode", "hybrid");
        body.put("topK", clamp(config.getRetrieveTopK(), 1, 20));
        body.put("maxCharsPerChunk", MAX_CHARS_PER_CHUNK);
        if (filters != null && filters.isObject() && !filters.isEmpty()) {
            body.put("filters", aiJson.mapper().convertValue(filters, Map.class));
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Internal-Token", config.getInternalToken());
        try {
            String response = knowledgeRetrieveRestTemplate.postForObject(
                    "http://" + serviceId + RETRIEVE_PATH,
                    new HttpEntity<>(body, headers),
                    String.class);
            return parse(response);
        } catch (Exception e) {
            log.warn("知识检索失败，本次不带引用: service={}, error={}", serviceId, e.getMessage());
            return RetrieveResult.unavailable("知识检索不可用");
        }
    }

    private RetrieveResult parse(String response) {
        if (!StringUtils.hasText(response)) {
            return RetrieveResult.unavailable("知识检索返回空响应");
        }
        JsonNode root = aiJson.tryRead(response);
        if (root == null || root.path("code").asInt(-1) != 0) {
            log.debug("知识检索返回业务错误: code={}, message={}",
                    root == null ? null : root.path("code").asInt(-1),
                    root == null ? null : root.path("message").asText(""));
            return RetrieveResult.unavailable("知识检索不可用");
        }
        JsonNode data = root.path("data");
        List<RetrievedChunk> chunks = new ArrayList<>();
        JsonNode list = data.path("chunks");
        if (list.isArray()) {
            for (JsonNode item : list) {
                RetrievedChunk chunk = toChunk(item);
                if (chunk != null) {
                    chunks.add(chunk);
                }
            }
        }
        return new RetrieveResult(true,
                text(data, "mode", "keyword"),
                data.path("vectorUsed").asBoolean(false),
                data.path("fallback").asBoolean(false),
                List.copyOf(chunks),
                data.path("citations"),
                null);
    }

    private RetrievedChunk toChunk(JsonNode item) {
        String chunkId = text(item, "chunkId", null);
        if (chunkId == null) {
            return null;
        }
        return new RetrievedChunk(
                chunkId,
                text(item, "documentId", null),
                text(item, "documentTitle", null),
                item.path("version").asInt(1),
                text(item, "headingPath", null),
                text(item, "chunkType", null),
                text(item, "text", ""),
                text(item, "snippet", ""),
                item.path("score").asDouble(0),
                text(item, "sensitivity", null));
    }

    private String text(JsonNode node, String field, String fallback) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return fallback;
        }
        String text = value.asText();
        return StringUtils.hasText(text) ? text : fallback;
    }

    private int clamp(Integer value, int min, int max) {
        int v = value == null ? min : value;
        return Math.max(min, Math.min(max, v));
    }

    public record RetrievedChunk(String chunkId,
                                 String documentId,
                                 String documentTitle,
                                 int version,
                                 String headingPath,
                                 String chunkType,
                                 String text,
                                 String snippet,
                                 double score,
                                 String sensitivity) {
    }

    public record RetrieveResult(boolean available,
                                 String mode,
                                 boolean vectorUsed,
                                 boolean fallback,
                                 List<RetrievedChunk> chunks,
                                 JsonNode citations,
                                 String message) {

        public static RetrieveResult unavailable(String message) {
            return new RetrieveResult(false, "keyword", false, true, List.of(), null, message);
        }

        public boolean isEmpty() {
            return chunks == null || chunks.isEmpty();
        }
    }
}
