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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 物料目录读取通道（free-ai → free-page）。
 * <p>
 * 物料是永久共享资源（图片 / 图标 / JSON），生成页面时按模块映射取可用物料，
 * 再按需求文本的相关度挑少量注入 {@code platformResources.materials}。
 * <p>
 * 失败、超时、未配置都降级为空列表 —— 物料是增强，不应阻塞生成。
 */
@Slf4j
@Component
public class MaterialCatalogClient {

    private static final String LIST_PATH = "/api/materials/list";
    private static final int PAGE_SIZE = 200;
    private static final int MAX_PAGES = 10;
    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";
    private static final Set<String> ALLOWED_TYPES = Set.of("image", "icon", "json");
    private static final String MATERIAL_URL_MARKER = "/api/materials/asset?";

    private final RestTemplate pageResourceRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;

    /**
     * moduleId → 该模块物料清单的短缓存。
     * <p>
     * 物料是永久共享资源、列表变化很少，但每次生成都会分页拉一遍（最多 10 页）。
     * 相关度排序仍按本次需求实时计算，这里只缓存「清单」。
     */
    private final Map<Long, MaterialCacheEntry> cache = new ConcurrentHashMap<>();

    public MaterialCatalogClient(
            @Qualifier("pageResourceRestTemplate") RestTemplate pageResourceRestTemplate,
            AiJson aiJson,
            AiProperties properties) {
        this.pageResourceRestTemplate = pageResourceRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
    }

    /**
     * 取当前模块可用且与需求相关的物料（类型 / 数量受配置约束）。
     *
     * @param message  用户需求文本
     * @param moduleId 当前模块；为空时不注入（避免把其它项目的素材带进来）
     */
    public List<MaterialItem> findRelevant(String message, Long moduleId) {
        AiProperties.Materials config = properties.getMaterials();
        if (config == null || !config.isEnabled()) {
            return List.of();
        }
        if (moduleId == null || !StringUtils.hasText(message)) {
            return List.of();
        }
        List<MaterialItem> all = fetchAll(moduleId);
        if (all.isEmpty()) {
            return List.of();
        }
        return select(all, message, config);
    }

    private List<MaterialItem> fetchAll(Long moduleId) {
        AiProperties.Validation validation = properties.getValidation();
        if (validation == null || !validation.isEnabled()) {
            return List.of();
        }
        String serviceId = validation.getPageServiceId() == null
                ? "" : validation.getPageServiceId().trim();
        if (!serviceId.matches(SERVICE_ID_PATTERN)) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        MaterialCacheEntry cached = cache.get(moduleId);
        if (cached != null && now < cached.expiresAt()) {
            return cached.items();
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        List<MaterialItem> result = new ArrayList<>();
        boolean failed = false;
        for (int page = 1; page <= MAX_PAGES; page++) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("page", page);
            body.put("pageSize", PAGE_SIZE);
            body.put("moduleId", moduleId);
            try {
                String response = pageResourceRestTemplate.postForObject(
                        "http://" + serviceId + LIST_PATH,
                        new HttpEntity<>(body, headers), String.class);
                JsonNode root = aiJson.tryRead(response);
                if (root == null || root.path("code").asInt(-1) != 0) {
                    failed = true;
                    break;
                }
                JsonNode data = root.path("data");
                JsonNode list = data.path("list");
                if (!list.isArray() || list.isEmpty()) {
                    break;
                }
                for (JsonNode item : list) {
                    MaterialItem mapped = toItem(item);
                    if (mapped != null) {
                        result.add(mapped);
                    }
                }
                int total = data.path("total").asInt(0);
                if (total <= 0 || result.size() >= total || list.size() < PAGE_SIZE) {
                    break;
                }
            } catch (RuntimeException e) {
                // 物料是增强：读不到按「没有物料」继续，绝不阻塞生成
                log.debug("物料目录拉取失败，本次不注入物料: {}", e.getMessage());
                failed = true;
                break;
            }
        }
        long ttl = failed
                ? millisOr(validation.getFailureCacheTtl(), 30_000L)
                : millisOr(validation.getCacheTtl(), 300_000L);
        cache.put(moduleId, new MaterialCacheEntry(List.copyOf(result), now + Math.max(ttl, 1_000L)));
        return failed ? List.of() : result;
    }

    private static long millisOr(java.time.Duration value, long fallback) {
        return value == null ? fallback : Math.max(value.toMillis(), 1_000L);
    }

    private record MaterialCacheEntry(List<MaterialItem> items, long expiresAt) {
    }

    private static MaterialItem toItem(JsonNode item) {
        if (item == null || !item.isObject()) {
            return null;
        }
        String type = text(item, "type");
        String name = text(item, "name");
        String url = text(item, "url");
        if (!ALLOWED_TYPES.contains(type) || !StringUtils.hasText(name)
                || !StringUtils.hasText(url) || !url.contains(MATERIAL_URL_MARKER)) {
            return null;
        }
        List<String> tags = new ArrayList<>();
        JsonNode tagNode = item.get("tags");
        if (tagNode != null && tagNode.isArray()) {
            for (JsonNode tag : tagNode) {
                if (tag.isTextual() && StringUtils.hasText(tag.asText())) {
                    tags.add(tag.asText());
                }
            }
        }
        Integer width = intOrNull(item.get("width"));
        Integer height = intOrNull(item.get("height"));
        return new MaterialItem(name, type, url, tags, width, height);
    }

    private List<MaterialItem> select(List<MaterialItem> all, String message,
                                     AiProperties.Materials config) {
        List<Scored> scored = new ArrayList<>();
        for (MaterialItem item : all) {
            int score = score(message, item);
            if (score > 0) {
                scored.add(new Scored(item, score));
            }
        }
        if (scored.isEmpty()) {
            return List.of();
        }
        scored.sort(Comparator.comparingInt(Scored::score).reversed()
                .thenComparing(item -> item.item().name()));
        List<MaterialItem> result = new ArrayList<>();
        int icons = 0;
        int images = 0;
        int json = 0;
        for (Scored candidate : scored) {
            MaterialItem item = candidate.item();
            if ("icon".equals(item.type()) && icons < Math.max(0, config.getMaxIcons())) {
                result.add(item);
                icons++;
            } else if ("image".equals(item.type()) && images < Math.max(0, config.getMaxImages())) {
                result.add(item);
                images++;
            } else if ("json".equals(item.type()) && json < Math.max(0, config.getMaxJson())) {
                result.add(item);
                json++;
            }
        }
        return result;
    }

    /**
     * 相关度：标签必须完整出现在需求里（避免「交易单元」误命中「交易日历」这种普通词切分歧义），
     * 名称支持整名命中或至少 2 个 2-gram 重叠。
     */
    private static int score(String message, MaterialItem item) {
        String query = message.toLowerCase(Locale.ROOT);
        int score = 0;
        if (item.tags() != null) {
            for (String tag : item.tags()) {
                String normalized = tag == null ? "" : tag.trim().toLowerCase(Locale.ROOT);
                if (normalized.length() >= 2 && query.contains(normalized)) {
                    score += 20 + normalized.length();
                }
            }
        }
        String name = item.name() == null ? "" : item.name().trim().toLowerCase(Locale.ROOT);
        if (name.length() >= 2 && query.contains(name)) {
            score += 40;
        } else if (!name.isEmpty()) {
            Set<String> queryBigrams = bigrams(message);
            Set<String> nameBigrams = bigrams(name);
            int shared = 0;
            for (String bg : queryBigrams) {
                if (nameBigrams.contains(bg)) {
                    shared++;
                }
            }
            if (shared >= 2) {
                score += shared * 3;
            }
        }
        return score;
    }

    private static Set<String> bigrams(String text) {
        if (!StringUtils.hasText(text)) {
            return Set.of();
        }
        String normalized = text.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s，。、；：！？,.;:!?\"'（）()\\[\\]{}<>《》-]+", "");
        Set<String> result = new LinkedHashSet<>();
        for (int index = 0; index + 2 <= normalized.length(); index++) {
            result.add(normalized.substring(index, index + 2));
        }
        return result;
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        return value != null && value.isValueNode() ? value.asText() : null;
    }

    private static Integer intOrNull(JsonNode node) {
        return node != null && node.isNumber() ? node.asInt() : null;
    }

    private record Scored(MaterialItem item, int score) {
    }

    public record MaterialItem(String name, String type, String url, List<String> tags,
                               Integer width, Integer height) {
    }
}
