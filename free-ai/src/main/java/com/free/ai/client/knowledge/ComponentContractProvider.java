package com.free.ai.client.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.free.ai.config.AiProperties;
import com.free.ai.support.AiJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按组件类型读取 free-knowledge 的派生契约（propsSchema / childTypes）。
 * <p>
 * 契约是校验增强信息：不可达或缺失时只影响 UNKNOWN_PROP / PROP_TYPE 的告警，
 * 不会把生成结果判为失败。每个类型带独立 TTL 缓存，避免同一页面重复拉取。
 */
@Slf4j
@Component
public class ComponentContractProvider {

    private static final String DETAIL_PATH = "/api/knowledge/components/detail?type=";
    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";

    private final RestTemplate knowledgeRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public ComponentContractProvider(@Qualifier("knowledgeRestTemplate") RestTemplate knowledgeRestTemplate,
                                     AiJson aiJson,
                                     AiProperties properties) {
        this.knowledgeRestTemplate = knowledgeRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
    }

    public ComponentContract get(String type) {
        if (!StringUtils.hasText(type)) {
            return ComponentContract.missing();
        }
        AiProperties.Knowledge config = properties.getKnowledge();
        if (config == null || !config.isEnabled()) {
            return ComponentContract.missing();
        }
        long now = System.currentTimeMillis();
        CacheEntry entry = cache.get(type);
        if (entry != null && now < entry.expiresAt()) {
            return entry.contract();
        }
        ComponentContract loaded = load(config, type);
        long ttl = loaded.available()
                ? config.getContractCacheTtl().toMillis()
                : config.getContractFailureCacheTtl().toMillis();
        cache.put(type, new CacheEntry(loaded, System.currentTimeMillis() + Math.max(ttl, 1_000L)));
        return loaded;
    }

    private ComponentContract load(AiProperties.Knowledge config, String type) {
        String serviceId = config.getServiceId() == null ? "" : config.getServiceId().trim();
        if (!serviceId.matches(SERVICE_ID_PATTERN)) {
            return ComponentContract.missing();
        }
        try {
            String response = knowledgeRestTemplate.getForObject(
                    "http://" + serviceId + DETAIL_PATH + URLEncoder.encode(type, StandardCharsets.UTF_8),
                    String.class);
            if (!StringUtils.hasText(response)) {
                return ComponentContract.missing();
            }
            JsonNode root = aiJson.tryRead(response);
            if (root == null || root.path("code").asInt(-1) != 0) {
                return ComponentContract.missing();
            }
            JsonNode data = root.path("data");
            JsonNode props = data.path("propsSchema");
            JsonNode childTypes = data.path("childTypes");
            JsonNode styleDefaults = data.path("styleDefaults");
            String schemaSource = data.path("schemaSource").asText(null);
            boolean hasProps = props.isObject() && !props.isEmpty();
            boolean hasChildTypes = childTypes.isArray() && !childTypes.isEmpty();
            boolean hasStyleDefaults = styleDefaults.isObject() && !styleDefaults.isEmpty();
            if (!hasProps && !hasChildTypes && !hasStyleDefaults && !StringUtils.hasText(schemaSource)) {
                return ComponentContract.missing();
            }
            return new ComponentContract(
                    hasProps ? props : null,
                    hasChildTypes ? childTypes : null,
                    hasStyleDefaults ? styleDefaults : null,
                    schemaSource,
                    true);
        } catch (Exception e) {
            log.debug("组件契约拉取失败: type={}, error={}", type, e.getMessage());
            return ComponentContract.missing();
        }
    }

    public record ComponentContract(JsonNode propsSchema,
                                    JsonNode childTypes,
                                    JsonNode styleDefaults,
                                    String schemaSource,
                                    boolean available) {

        public static ComponentContract missing() {
            return new ComponentContract(null, null, null, null, false);
        }

        public boolean hasProps() {
            return propsSchema != null && propsSchema.isObject() && !propsSchema.isEmpty();
        }
    }

    private record CacheEntry(ComponentContract contract, long expiresAt) {
    }
}
