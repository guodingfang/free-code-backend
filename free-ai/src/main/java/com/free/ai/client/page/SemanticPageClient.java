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

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按需读取 free-page 的业务语义：字典项与数据源契约。
 * <p>
 * 与 {@link PageResourceClient} 的区别：那边只拉「有哪些 code」用于存在性校验，
 * 这里只在 Plan 明确引用某个字典 / 数据源后，才去取具体内容，避免整库注入。
 * 任何失败都返回空结果，由调用方降级为 warning。
 */
@Slf4j
@Component
public class SemanticPageClient {

    private static final String DICT_LIST_PATH = "/api/dicts/list";
    private static final String DATA_SOURCE_DETAIL_PATH = "/api/dataSources/detail?id=";
    private static final String SERVICE_ID_PATTERN = "^[A-Za-z0-9._-]+$";

    private final RestTemplate pageResourceRestTemplate;
    private final AiJson aiJson;
    private final AiProperties properties;

    public SemanticPageClient(@Qualifier("pageResourceRestTemplate") RestTemplate pageResourceRestTemplate,
                              AiJson aiJson,
                              AiProperties properties) {
        this.pageResourceRestTemplate = pageResourceRestTemplate;
        this.aiJson = aiJson;
        this.properties = properties;
    }

    /**
     * 读取一个字典的选项（label / value）。字典不存在或不可达时返回空列表。
     */
    public List<DictItem> dictItems(String dictType, int maxItems) {
        String serviceId = pageServiceId();
        if (!StringUtils.hasText(dictType) || !StringUtils.hasText(serviceId)) {
            return List.of();
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("page", 1);
            body.put("pageSize", 20);
            body.put("dictType", dictType.trim());
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            String response = pageResourceRestTemplate.postForObject(
                    "http://" + serviceId + DICT_LIST_PATH,
                    new HttpEntity<>(body, headers),
                    String.class);
            if (!StringUtils.hasText(response)) {
                return List.of();
            }
            JsonNode root = aiJson.tryRead(response);
            if (root == null || root.path("code").asInt(-1) != 0) {
                return List.of();
            }
            JsonNode list = root.path("data").path("list");
            if (!list.isArray() || list.isEmpty()) {
                return List.of();
            }
            JsonNode items = null;
            for (JsonNode dict : list) {
                String type = dict.path("dictType").asText("");
                if (type.equalsIgnoreCase(dictType.trim())) {
                    items = dict.get("items");
                    break;
                }
            }
            if (items == null || !items.isArray()) {
                return List.of();
            }
            List<DictItem> result = new ArrayList<>();
            for (JsonNode item : items) {
                if (result.size() >= Math.max(1, maxItems)) {
                    break;
                }
                String label = text(item, "label");
                String value = text(item, "value");
                if (!StringUtils.hasText(value)) {
                    value = text(item, "code");
                }
                if (!StringUtils.hasText(label) && !StringUtils.hasText(value)) {
                    continue;
                }
                result.add(new DictItem(label, value));
            }
            return result;
        } catch (Exception e) {
            log.debug("字典项拉取失败: dictType={}, error={}", dictType, e.getMessage());
            return List.of();
        }
    }

    /**
     * 读取数据源契约原文；不存在或不可达返回 null。
     */
    public JsonNode dataSourceContract(Long dataSourceId) {
        String serviceId = pageServiceId();
        if (dataSourceId == null || !StringUtils.hasText(serviceId)) {
            return null;
        }
        try {
            String response = pageResourceRestTemplate.getForObject(
                    "http://" + serviceId + DATA_SOURCE_DETAIL_PATH
                            + URLEncoder.encode(String.valueOf(dataSourceId), StandardCharsets.UTF_8),
                    String.class);
            if (!StringUtils.hasText(response)) {
                return null;
            }
            JsonNode root = aiJson.tryRead(response);
            if (root == null || root.path("code").asInt(-1) != 0) {
                return null;
            }
            JsonNode contract = root.path("data").get("contract");
            return contract == null || contract.isNull() ? null : contract;
        } catch (Exception e) {
            log.debug("数据源契约拉取失败: id={}, error={}", dataSourceId, e.getMessage());
            return null;
        }
    }

    private String pageServiceId() {
        AiProperties.Validation validation = properties.getValidation();
        if (validation == null || !validation.isEnabled()) {
            return null;
        }
        String serviceId = validation.getPageServiceId() == null
                ? "" : validation.getPageServiceId().trim();
        return serviceId.matches(SERVICE_ID_PATTERN) ? serviceId : null;
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isValueNode() ? value.asText() : null;
    }

    public record DictItem(String label, String value) {
    }
}
