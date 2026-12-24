package com.free.ai.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.client.page.MaterialCatalogClient;
import com.free.ai.client.knowledge.MetricsClient;
import com.free.ai.client.page.SemanticPageClient;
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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 为「AI 助手直接生成」准备平台资源目录。
 * <p>
 * Plan → Generate 链路里，资源编码由 Plan 的 dataBindings 提供；但编辑器 AI 助手通常直接调
 * {@code page_generate}，没有 Plan，模型只能凭想象写绑定。这里按需求文本把真实存在的
 * 数据源 / 字典 / 变量 / 指标整理成紧凑目录注入上下文：
 * <ul>
 *   <li>数据源：code / name，命中需求的额外带裁剪后的 contract；</li>
 *   <li>字典：dictType / name / 选项（最多 50 项）；</li>
 *   <li>变量：code / name / 类型；</li>
 *   <li>指标：按需求检索到的定义、单位、粒度。</li>
 * </ul>
 * 所有上游失败都降级为空目录，不影响生成。
 */
@Slf4j
@Component
public class PlatformResourceCatalog {

    private static final int LIST_PAGE_SIZE = 100;
    private static final int MAX_DATA_SOURCE_NAMES = 12;
    private static final int MAX_DICT_NAMES = 12;
    private static final int MAX_VARIABLES = 20;
    private static final int MAX_DETAIL_ITEMS = 3;
    private static final int MAX_DICT_ITEMS = 50;
    private static final int MAX_SNIPPET = 200;

    private final RestTemplate pageResourceRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;
    private final SemanticPageClient pageClient;
    private final MetricsClient metricsClient;
    private final MaterialCatalogClient materialCatalogClient;

    /**
     * 三个全局资源清单（数据源 / 字典 / 变量）不随需求与模块变化，
     * 用与 {@code PageResourceClient} 相同的 TTL 口径缓存，避免每次生成都重复打 3 次 HTTP。
     * 之前每次生成都重新拉，失败时三次超时还会叠加在 SSE 开始之前。
     */
    private volatile ListCache listCache = new ListCache(null, 0L);

    public PlatformResourceCatalog(
            @Qualifier("pageResourceRestTemplate") RestTemplate pageResourceRestTemplate,
            AiJson aiJson,
            AiProperties properties,
            SemanticPageClient pageClient,
            MetricsClient metricsClient,
            MaterialCatalogClient materialCatalogClient) {
        this.pageResourceRestTemplate = pageResourceRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
        this.pageClient = pageClient;
        this.metricsClient = metricsClient;
        this.materialCatalogClient = materialCatalogClient;
    }

    public CatalogResult build(String message, Long moduleId) {
        AiProperties.Semantics config = properties.getSemantics();
        if (config == null || !config.isEnabled()) {
            return CatalogResult.empty();
        }
        AiProperties.Validation validation = properties.getValidation();
        if (validation == null || !validation.isEnabled()) {
            return CatalogResult.empty();
        }
        String serviceId = validation.getPageServiceId() == null
                ? "" : validation.getPageServiceId().trim();
        if (!serviceId.matches("^[A-Za-z0-9._-]+$")) {
            return CatalogResult.empty();
        }
        List<String> warnings = new ArrayList<>();
        ObjectNode payload = aiJson.mapper().createObjectNode();
        String text = message == null ? "" : message;

        ResourceLists lists = loadLists(serviceId, validation);
        putDataSources(payload, lists.dataSources(), text, config, warnings);
        putDicts(payload, lists.dicts(), text);
        putVariables(payload, lists.variables(), text);
        putMetrics(payload, text, moduleId, config);
        putMaterials(payload, text, moduleId);

        if (payload.isEmpty()) {
            return new CatalogResult(null, warnings);
        }
        payload.put("note", "只能引用这里的 code；dataSources[].contract.responseData 是可用字段；"
                + "素材只能用 materials[].url；没有匹配资源时保持静态结构并写 warnings，不要编造 code 或 URL");
        return new CatalogResult(payload, warnings);
    }

    private ResourceLists loadLists(String serviceId, AiProperties.Validation validation) {
        long now = System.currentTimeMillis();
        ListCache cache = listCache;
        if (cache.lists() != null && now < cache.expiresAt()) {
            return cache.lists();
        }
        ResourceLists loaded = new ResourceLists(
                load(serviceId, "/api/dataSources/list", "code", "name"),
                load(serviceId, "/api/dicts/list", "dictType", "dictTypeName"),
                load(serviceId, "/api/variables/list", "code", "name"));
        // 全部为空更可能是上游不可达（也可能真的没有资源）：用 failure-cache-ttl 短缓存，尽快重试；
        // 有数据时按 cache-ttl（默认 5 分钟）缓存。
        long ttl = loaded.isEmpty()
                ? millisOr(validation.getFailureCacheTtl(), 30_000L)
                : millisOr(validation.getCacheTtl(), 300_000L);
        listCache = new ListCache(loaded, now + Math.max(ttl, 1_000L));
        return loaded;
    }

    private static long millisOr(java.time.Duration value, long fallback) {
        return value == null ? fallback : Math.max(value.toMillis(), 1_000L);
    }

    private record ListCache(ResourceLists lists, long expiresAt) {
    }

    private record ResourceLists(List<NamedItem> dataSources, List<NamedItem> dicts,
                                 List<NamedItem> variables) {
        boolean isEmpty() {
            return dataSources.isEmpty() && dicts.isEmpty() && variables.isEmpty();
        }
    }

    // ---------------------------------------------------------------- 物料

    private void putMaterials(ObjectNode payload, String message, Long moduleId) {
        if (!StringUtils.hasText(message) || moduleId == null) {
            return;
        }
        List<MaterialCatalogClient.MaterialItem> items =
                materialCatalogClient.findRelevant(message, moduleId);
        if (items.isEmpty()) {
            return;
        }
        ArrayNode array = payload.putArray("materials");
        for (MaterialCatalogClient.MaterialItem item : items) {
            ObjectNode node = array.addObject();
            node.put("name", item.name());
            node.put("type", item.type());
            node.put("url", item.url());
            if (item.tags() != null && !item.tags().isEmpty()) {
                ArrayNode tags = node.putArray("tags");
                item.tags().forEach(tags::add);
            }
            if (item.width() != null) {
                node.put("width", item.width());
            }
            if (item.height() != null) {
                node.put("height", item.height());
            }
        }
    }

    // ---------------------------------------------------------------- 数据源

    private void putDataSources(ObjectNode payload, List<NamedItem> items, String message,
                                AiProperties.Semantics config, List<String> warnings) {
        if (items.isEmpty()) {
            warnings.add("平台数据源清单不可用，生成时不要引用 dataSourceCode");
            return;
        }
        List<NamedItem> ordered = orderByRelevance(items, message);
        ArrayNode array = payload.putArray("dataSources");
        int details = 0;
        for (NamedItem item : ordered) {
            if (item.key() == null) {
                continue;
            }
            ObjectNode node = array.addObject();
            node.put("code", item.key());
            putIfPresent(node, "name", item.name());
            if (item.id() != null && details < MAX_DETAIL_ITEMS && score(message, item) > 0) {
                JsonNode contract = pageClient.dataSourceContract(item.id());
                if (contract != null) {
                    JsonNode trimmed = trimContract(contract, config);
                    if (trimmed != null && !trimmed.isEmpty()) {
                        node.set("contract", trimmed);
                        details++;
                    }
                }
            }
            if (array.size() >= MAX_DATA_SOURCE_NAMES) {
                break;
            }
        }
        if (array.isEmpty()) {
            payload.remove("dataSources");
        }
    }

    // ---------------------------------------------------------------- 字典

    private void putDicts(ObjectNode payload, List<NamedItem> items, String message) {
        if (items.isEmpty()) {
            return;
        }
        List<NamedItem> ordered = orderByRelevance(items, message);
        ArrayNode array = payload.putArray("dicts");
        int details = 0;
        for (NamedItem item : ordered) {
            if (item.key() == null) {
                continue;
            }
            ObjectNode node = array.addObject();
            node.put("dictType", item.key());
            putIfPresent(node, "name", item.name());
            JsonNode rawItems = item.extra();
            if (details < MAX_DETAIL_ITEMS && rawItems != null && rawItems.isArray()
                    && !rawItems.isEmpty()) {
                ArrayNode options = node.putArray("items");
                int count = 0;
                for (JsonNode raw : rawItems) {
                    if (count >= MAX_DICT_ITEMS) {
                        break;
                    }
                    ObjectNode option = options.addObject();
                    putIfPresent(option, "label", text(raw, "label"));
                    String value = text(raw, "value");
                    if (!StringUtils.hasText(value)) {
                        value = text(raw, "code");
                    }
                    putIfPresent(option, "value", value);
                    count++;
                }
                details++;
            }
            if (array.size() >= MAX_DICT_NAMES) {
                break;
            }
        }
        if (array.isEmpty()) {
            payload.remove("dicts");
        }
    }

    // ---------------------------------------------------------------- 变量

    private void putVariables(ObjectNode payload, List<NamedItem> items, String message) {
        if (items.isEmpty()) {
            return;
        }
        List<NamedItem> ordered = orderByRelevance(items, message);
        ArrayNode array = payload.putArray("variables");
        for (NamedItem item : ordered) {
            if (item.key() == null) {
                continue;
            }
            ObjectNode node = array.addObject();
            node.put("code", item.key());
            putIfPresent(node, "name", item.name());
            putIfPresent(node, "type", text(item.extra(), "type"));
            if (array.size() >= MAX_VARIABLES) {
                break;
            }
        }
        if (array.isEmpty()) {
            payload.remove("variables");
        }
    }

    // ---------------------------------------------------------------- 指标

    private void putMetrics(ObjectNode payload, String message, Long moduleId,
                            AiProperties.Semantics config) {
        if (!StringUtils.hasText(message)) {
            return;
        }
        MetricsClient.ResolveResult resolved = metricsClient.resolve(
                null, message, moduleId, config.getMaxMetrics());
        if (!resolved.available() || resolved.isEmpty()) {
            return;
        }
        ArrayNode array = payload.putArray("metrics");
        for (MetricsClient.MetricDef metric : resolved.metrics()) {
            ObjectNode node = array.addObject();
            node.put("code", metric.code());
            putIfPresent(node, "name", metric.name());
            putIfPresent(node, "unit", metric.unit());
            putIfPresent(node, "calcMode", metric.calcMode());
            putIfPresent(node, "granularity", metric.granularity());
            String definition = metric.definition();
            if (definition != null && definition.length() > MAX_SNIPPET) {
                definition = definition.substring(0, MAX_SNIPPET) + "…";
            }
            putIfPresent(node, "definition", definition);
        }
    }

    // ---------------------------------------------------------------- 列表与排序

    private List<NamedItem> load(String serviceId, String path, String keyField, String nameField) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("page", 1);
            body.put("pageSize", LIST_PAGE_SIZE);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            String response = pageResourceRestTemplate.postForObject(
                    "http://" + serviceId + path, new HttpEntity<>(body, headers), String.class);
            if (!StringUtils.hasText(response)) {
                return List.of();
            }
            JsonNode root = aiJson.tryRead(response);
            if (root == null || root.path("code").asInt(-1) != 0) {
                return List.of();
            }
            JsonNode data = root.path("data");
            JsonNode list = data.isArray() ? data : data.path("list");
            if (!list.isArray()) {
                return List.of();
            }
            List<NamedItem> result = new ArrayList<>();
            for (JsonNode item : list) {
                String key = text(item, keyField);
                if (!StringUtils.hasText(key)) {
                    continue;
                }
                Long id = item.path("id").isNumber() ? item.path("id").asLong() : null;
                result.add(new NamedItem(key, text(item, nameField), id, item));
            }
            return result;
        } catch (Exception e) {
            log.debug("资源目录拉取失败: path={}, error={}", path, e.getMessage());
            return List.of();
        }
    }

    private List<NamedItem> orderByRelevance(List<NamedItem> items, String message) {
        List<NamedItem> copy = new ArrayList<>(items);
        copy.sort(Comparator.comparingInt((NamedItem item) -> score(message, item)).reversed());
        return copy;
    }

    private int score(String message, NamedItem item) {
        if (!StringUtils.hasText(message)) {
            return 0;
        }
        int score = 0;
        String lower = message.toLowerCase(Locale.ROOT);
        if (item.key() != null && lower.contains(item.key().toLowerCase(Locale.ROOT))) {
            score += 3;
        }
        if (item.name() != null && lower.contains(item.name().toLowerCase(Locale.ROOT))) {
            score += 2;
        }
        return score;
    }

    // ---------------------------------------------------------------- 裁剪

    private JsonNode trimContract(JsonNode contract, AiProperties.Semantics config) {
        if (contract == null || !contract.isObject()) {
            return null;
        }
        ObjectNode out = aiJson.mapper().createObjectNode();
        JsonNode request = contract.get("request");
        if (request != null && request.isObject()) {
            ObjectNode req = out.putObject("request");
            copyScalar(request, req, "method");
            copyScalar(request, req, "url");
            copyScalar(request, req, "path");
        }
        JsonNode response = contract.get("responseData");
        if (response == null) {
            response = contract.get("response");
        }
        if (response != null) {
            int[] remaining = {Math.max(1, config.getMaxContractFields())};
            JsonNode trimmed = trimValue(response, 1, config, remaining);
            if (trimmed != null) {
                out.set("responseData", trimmed);
            }
        }
        return out.isEmpty() ? null : out;
    }

    private JsonNode trimValue(JsonNode node, int depth, AiProperties.Semantics config,
                               int[] remaining) {
        if (node == null || remaining[0] <= 0) {
            return null;
        }
        if (node.isObject()) {
            ObjectNode obj = aiJson.mapper().createObjectNode();
            var fields = node.fields();
            while (fields.hasNext() && remaining[0] > 0) {
                var entry = fields.next();
                JsonNode value = entry.getValue();
                if (depth >= config.getMaxContractDepth() && !value.isValueNode()) {
                    continue;
                }
                JsonNode child = trimValue(value, depth + 1, config, remaining);
                if (child != null) {
                    obj.set(entry.getKey(), child);
                    remaining[0]--;
                }
            }
            return obj;
        }
        if (node.isArray()) {
            ArrayNode array = aiJson.mapper().createArrayNode();
            if (!node.isEmpty() && depth < config.getMaxContractDepth()) {
                JsonNode child = trimValue(node.get(0), depth + 1, config, remaining);
                if (child != null) {
                    array.add(child);
                }
            }
            return array;
        }
        remaining[0]--;
        return node;
    }

    private void copyScalar(JsonNode from, ObjectNode to, String field) {
        JsonNode value = from.get(field);
        if (value != null && value.isValueNode()) {
            to.set(field, value);
        }
    }

    private String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        return value != null && value.isValueNode() ? value.asText() : null;
    }

    private void putIfPresent(ObjectNode node, String field, String value) {
        if (StringUtils.hasText(value)) {
            node.put(field, value);
        }
    }

    private record NamedItem(String key, String name, Long id, JsonNode extra) {
    }

    public record CatalogResult(JsonNode payload, List<String> warnings) {
        static CatalogResult empty() {
            return new CatalogResult(null, List.of());
        }
    }
}
