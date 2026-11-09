package com.free.ai.client.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.config.AiProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 从 free-knowledge 只读拉取组件能力目录，补齐前端未上传的 {@code context.componentCatalog}。
 * <p>
 * 目录只做「类型 + 语义」摘要（不含 props 契约），控制上下文体积；结果带 TTL 缓存，
 * 失败也做短负缓存，避免 free-knowledge 抖动时每个生成请求都多等一次 1.5s 超时。
 * <p>
 * 这里使用独立的 RestTemplate，<b>不能复用</b>带 LLM Authorization 的 WebClient，
 * 否则会把模型密钥带到知识域。
 */
@Slf4j
@Component
public class KnowledgeComponentCatalogProvider implements ComponentCatalogProvider {

    private static final String LIST_PATH = "/api/knowledge/components/list";
    /** 服务名只允许 Nacos 服务名合法字符，避免把配置值拼成任意 URL */
    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";

    private final RestTemplate knowledgeRestTemplate;
    private final ObjectMapper objectMapper;
    private final AiProperties properties;

    private volatile CacheEntry cache = new CacheEntry(null, 0L);

    public KnowledgeComponentCatalogProvider(
                                             @Qualifier("knowledgeRestTemplate") RestTemplate knowledgeRestTemplate,
                                             ObjectMapper objectMapper,
                                             AiProperties properties) {
        this.knowledgeRestTemplate = knowledgeRestTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public JsonNode fetchCatalog() {
        AiProperties.Knowledge config = properties.getKnowledge();
        if (config == null || !config.isEnabled()) {
            return null;
        }
        long now = System.currentTimeMillis();
        CacheEntry snapshot = cache;
        if (now < snapshot.expiresAt()) {
            return snapshot.value();
        }
        synchronized (this) {
            snapshot = cache;
            if (now < snapshot.expiresAt()) {
                return snapshot.value();
            }
            JsonNode value = load(config);
            long ttl = value == null
                    ? config.getFailureCacheTtl().toMillis()
                    : config.getCacheTtl().toMillis();
            cache = new CacheEntry(value, System.currentTimeMillis() + Math.max(ttl, 1_000L));
            return value;
        }
    }

    private JsonNode load(AiProperties.Knowledge config) {
        String serviceId = config.getServiceId() == null ? "" : config.getServiceId().trim();
        if (serviceId.isEmpty()) {
            return null;
        }
        if (!serviceId.matches(SERVICE_ID_PATTERN)) {
            log.warn("ai.knowledge.service-id 非法，跳过组件目录拉取: {}", serviceId);
            return null;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("page", 1);
        body.put("pageSize", Math.max(1, config.getMaxComponents()));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            String response = knowledgeRestTemplate.postForObject(
                    "http://" + serviceId + LIST_PATH,
                    new HttpEntity<>(body, headers),
                    String.class);
            return parse(response, config.getMaxComponents());
        } catch (RestClientException e) {
            log.warn("组件目录拉取失败，本次生成不带目录: service={}, error={}", serviceId, e.getMessage());
            return null;
        } catch (Exception e) {
            log.warn("组件目录解析失败，本次生成不带目录: service={}, error={}", serviceId, e.getMessage());
            return null;
        }
    }

    private JsonNode parse(String response, int maxComponents) throws Exception {
        if (response == null || response.isBlank()) {
            return null;
        }
        JsonNode root = objectMapper.readTree(response);
        if (root.path("code").asInt(-1) != 0) {
            log.debug("组件目录返回业务错误: code={}, message={}",
                    root.path("code").asInt(-1), root.path("message").asText(""));
            return null;
        }
        JsonNode list = root.path("data").path("list");
        if (!list.isArray() || list.isEmpty()) {
            return null;
        }
        ArrayNode compact = objectMapper.createArrayNode();
        for (JsonNode item : list) {
            String type = text(item, "type");
            if (type == null) {
                continue;
            }
            ObjectNode node = objectMapper.createObjectNode();
            node.put("type", type);
            putText(node, "name", text(item, "name"));
            putText(node, "group", text(item, "groupName"));
            putText(node, "source", text(item, "source"));
            putText(node, "desc", text(item, "semanticDesc"));
            putText(node, "useWhen", text(item, "useWhen"));
            JsonNode childTypes = item.get("childTypes");
            if (childTypes != null && childTypes.isArray() && !childTypes.isEmpty()) {
                node.set("childTypes", childTypes);
            }
            compact.add(node);
            if (compact.size() >= Math.max(1, maxComponents)) {
                break;
            }
        }
        return compact.isEmpty() ? null : compact;
    }

    private void putText(ObjectNode node, String field, String value) {
        if (value != null) {
            node.put(field, value);
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text;
    }

    private record CacheEntry(JsonNode value, long expiresAt) {
    }
}
