package com.free.knowledge.client.page;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从 free-page 只读同步组件目录。
 * <p>
 * 只读已启用（status=published）的组件，分页拉取；失败返回已取到的部分或空列表，
 * 由调用方决定是否报错。同步时带 {@code includeSchema=1}，一次取回整页组件的描述符
 * （Mongo component_schemas.schema），供派生机器可读契约使用。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ComponentSourceClient {

    private static final String COMPONENT_LIST_URL = "http://free-page/api/components/list";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 20;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final RestTemplate loadBalancedRestTemplate;
    private final ObjectMapper objectMapper;

    public List<SourceComponent> fetchEnabled() {
        List<SourceComponent> result = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("page", page);
            body.put("pageSize", PAGE_SIZE);
            body.put("status", "published");
            body.put("includeContent", 0);
            body.put("includeSchema", 1);
            try {
                String response = loadBalancedRestTemplate.postForObject(
                        COMPONENT_LIST_URL, body, String.class);
                if (response == null || response.isBlank()) {
                    break;
                }
                JsonNode root = objectMapper.readTree(response);
                if (root.path("code").asInt(-1) != 0) {
                    log.warn("free-page components list 返回业务错误: code={}, message={}",
                            root.path("code").asInt(-1), root.path("message").asText(""));
                    break;
                }
                JsonNode data = root.path("data");
                JsonNode list = data.path("list");
                if (!list.isArray() || list.isEmpty()) {
                    break;
                }
                for (JsonNode node : list) {
                    SourceComponent component = parse(node);
                    if (component != null) {
                        result.add(component);
                    }
                }
                long total = data.path("total").asLong(result.size());
                if (result.size() >= total) {
                    break;
                }
            } catch (RestClientException e) {
                log.warn("free-page components list 调用失败: page={}, error={}", page, e.getMessage());
                break;
            } catch (Exception e) {
                log.warn("free-page components list 响应解析失败: page={}, error={}", page, e.getMessage());
                break;
            }
        }
        return result;
    }

    private SourceComponent parse(JsonNode node) {
        String code = text(node.get("code"));
        if (code == null || code.isBlank()) {
            return null;
        }
        List<String> childTypes = new ArrayList<>();
        JsonNode children = node.get("childTypes");
        if (children != null && children.isArray()) {
            for (JsonNode child : children) {
                if (child.isTextual() && !child.asText().isBlank()) {
                    childTypes.add(child.asText());
                }
            }
        }
        return new SourceComponent(code.trim(),
                text(node.get("name")),
                text(node.get("groupName")),
                text(node.get("type")),
                text(node.get("description")),
                childTypes,
                text(node.get("version")),
                schemaOf(node.get("schema")));
    }

    /** 描述符只在 system/business 组件上存在；composite 返回 null */
    private Map<String, Object> schemaOf(JsonNode schemaNode) {
        if (schemaNode == null || !schemaNode.isObject() || schemaNode.isEmpty()) {
            return null;
        }
        return objectMapper.convertValue(schemaNode, MAP_TYPE);
    }

    private String text(JsonNode node) {
        return node == null || node.isNull() || !node.isValueNode() ? null : node.asText();
    }

    public record SourceComponent(String code, String name, String groupName, String source,
                                  String description, List<String> childTypes, String version,
                                  Map<String, Object> schema) {
    }
}
