package com.free.ai.client.page;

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

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 只读拉取 free-page 的数据源 / 字典 / 变量 / 模块清单，用于校验生成结果里的资源引用。
 * <p>
 * 列表接口不支持按 id 批量过滤，因此整类清单带 TTL 缓存；任一类型不可达或条数超过上限时，
 * 该类型标记为 unavailable，校验侧降级为 warning 而不是误报缺失。
 */
@Slf4j
@Component
public class PageResourceClient {

    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";
    private static final String DATA_SOURCE_PATH = "/api/dataSources/list";
    private static final String DICT_PATH = "/api/dicts/list";
    private static final String VARIABLE_PATH = "/api/variables/list";
    private static final String MODULE_PATH = "/api/modules/list";

    private final RestTemplate pageResourceRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;

    private volatile CacheEntry cache = new CacheEntry(null, 0L);

    public PageResourceClient(@Qualifier("pageResourceRestTemplate") RestTemplate pageResourceRestTemplate,
                              AiJson aiJson,
                              AiProperties properties) {
        this.pageResourceRestTemplate = pageResourceRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
    }

    public ResourceSnapshot snapshot() {
        AiProperties.Validation config = properties.getValidation();
        if (config == null || !config.isEnabled()) {
            return ResourceSnapshot.unavailable("校验已禁用");
        }
        long now = System.currentTimeMillis();
        CacheEntry entry = cache;
        if (entry != null && now < entry.expiresAt()) {
            return entry.snapshot();
        }
        synchronized (this) {
            entry = cache;
            if (entry != null && now < entry.expiresAt()) {
                return entry.snapshot();
            }
            ResourceSnapshot loaded = load(config);
            long ttl = loaded.anyAvailable()
                    ? config.getCacheTtl().toMillis()
                    : config.getFailureCacheTtl().toMillis();
            cache = new CacheEntry(loaded, System.currentTimeMillis() + Math.max(ttl, 1_000L));
            return loaded;
        }
    }

    private ResourceSnapshot load(AiProperties.Validation config) {
        String serviceId = config.getPageServiceId() == null ? "" : config.getPageServiceId().trim();
        if (!serviceId.matches(SERVICE_ID_PATTERN)) {
            log.warn("ai.validation.page-service-id 非法，跳过资源校验: {}", serviceId);
            return ResourceSnapshot.unavailable("free-page 未配置");
        }
        int pageSize = Math.max(1, config.getMaxResources());
        ResourceType dataSources = loadList(serviceId, DATA_SOURCE_PATH, pageSize,
                "dataSources", true, item -> {
                    Set<String> keys = new HashSet<>();
                    add(keys, item, "id");
                    add(keys, item, "code");
                    return keys;
                });
        ResourceType dicts = loadList(serviceId, DICT_PATH, pageSize,
                "dicts", false, item -> {
                    Set<String> keys = new HashSet<>();
                    add(keys, item, "id");
                    add(keys, item, "dictType");
                    return keys;
                });
        ResourceType variables = loadList(serviceId, VARIABLE_PATH, pageSize,
                "variables", false, item -> {
                    Set<String> keys = new HashSet<>();
                    add(keys, item, "id");
                    add(keys, item, "code");
                    return keys;
                });
        // modules/list 直接返回数组
        ResourceType modules = loadList(serviceId, MODULE_PATH, pageSize,
                "modules", false, item -> {
                    Set<String> keys = new HashSet<>();
                    add(keys, item, "id");
                    add(keys, item, "code");
                    return keys;
                });
        return new ResourceSnapshot(
                dataSources.available(), Set.copyOf(dataSources.keys()),
                dataSources.idByCode(),
                dicts.available(), Set.copyOf(dicts.keys()),
                variables.available(), Set.copyOf(variables.keys()),
                modules.available(), Set.copyOf(modules.keys()));
    }

    private ResourceType loadList(String serviceId, String path, int pageSize,
                                  String label, boolean keepIdMapping,
                                  KeyExtractor extractor) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("page", 1);
            body.put("pageSize", pageSize);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            String response = pageResourceRestTemplate.postForObject(
                    "http://" + serviceId + path,
                    new HttpEntity<>(body, headers),
                    String.class);
            if (!StringUtils.hasText(response)) {
                return ResourceType.unavailable();
            }
            JsonNode root = aiJson.tryRead(response);
            if (root == null || root.path("code").asInt(-1) != 0) {
                return ResourceType.unavailable();
            }
            JsonNode data = root.path("data");
            JsonNode list = data.isArray() ? data : data.path("list");
            if (!list.isArray()) {
                return ResourceType.unavailable();
            }
            long total = data.isObject() ? data.path("total").asLong(list.size()) : list.size();
            if (total > list.size()) {
                log.debug("{} 清单超过单次拉取上限，跳过缺失判断: total={}, fetched={}",
                        label, total, list.size());
                return ResourceType.unavailable();
            }
            Set<String> keys = new HashSet<>();
            Map<String, Long> idByCode = new java.util.LinkedHashMap<>();
            for (JsonNode item : list) {
                keys.addAll(extractor.extract(item));
                if (keepIdMapping) {
                    collectIdByCode(item, idByCode);
                }
            }
            keys.remove("");
            return new ResourceType(true, keys, keepIdMapping ? Map.copyOf(idByCode) : Map.of());
        } catch (Exception e) {
            log.debug("{} 清单拉取失败，资源校验降级: service={}, error={}", label, serviceId, e.getMessage());
            return ResourceType.unavailable();
        }
    }

    private void add(Set<String> keys, JsonNode item, String field) {
        JsonNode value = item.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return;
        }
        String text = value.asText();
        if (StringUtils.hasText(text)) {
            keys.add(text.trim());
        }
    }

    /** code → id，供按 code 拉取数据源契约时使用 */
    private void collectIdByCode(JsonNode item, Map<String, Long> target) {
        JsonNode id = item.get("id");
        JsonNode code = item.get("code");
        if (id == null || !id.isNumber() || code == null || !code.isValueNode()) {
            return;
        }
        String key = code.asText();
        if (StringUtils.hasText(key)) {
            target.putIfAbsent(key.trim(), id.asLong());
        }
    }

    public record ResourceSnapshot(boolean dataSourceAvailable, Set<String> dataSources,
                                   Map<String, Long> dataSourceIdByCode,
                                   boolean dictAvailable, Set<String> dictTypes,
                                   boolean variableAvailable, Set<String> variableCodes,
                                   boolean moduleAvailable, Set<String> moduleKeys,
                                   String unavailableReason) {

        /** 兼容既有调用方：没有 code→id 映射 */
        public ResourceSnapshot(boolean dataSourceAvailable, Set<String> dataSources,
                                boolean dictAvailable, Set<String> dictTypes,
                                boolean variableAvailable, Set<String> variableCodes,
                                boolean moduleAvailable, Set<String> moduleKeys) {
            this(dataSourceAvailable, dataSources, Map.of(), dictAvailable, dictTypes,
                    variableAvailable, variableCodes, moduleAvailable, moduleKeys, null);
        }

        public ResourceSnapshot(boolean dataSourceAvailable, Set<String> dataSources,
                                Map<String, Long> dataSourceIdByCode,
                                boolean dictAvailable, Set<String> dictTypes,
                                boolean variableAvailable, Set<String> variableCodes,
                                boolean moduleAvailable, Set<String> moduleKeys) {
            this(dataSourceAvailable, dataSources, dataSourceIdByCode, dictAvailable, dictTypes,
                    variableAvailable, variableCodes, moduleAvailable, moduleKeys, null);
        }

        public static ResourceSnapshot unavailable(String reason) {
            return new ResourceSnapshot(false, Set.of(), Map.of(), false, Set.of(),
                    false, Set.of(), false, Set.of(), reason);
        }

        public boolean anyAvailable() {
            return dataSourceAvailable || dictAvailable || variableAvailable || moduleAvailable;
        }
    }

    private record ResourceType(boolean available, Set<String> keys, Map<String, Long> idByCode) {
        static ResourceType unavailable() {
            return new ResourceType(false, Set.of(), Map.of());
        }
    }

    @FunctionalInterface
    private interface KeyExtractor {
        Set<String> extract(JsonNode item);
    }

    private record CacheEntry(ResourceSnapshot snapshot, long expiresAt) {
    }
}
