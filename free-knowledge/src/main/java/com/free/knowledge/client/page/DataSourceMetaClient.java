package com.free.knowledge.client.page;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 只读调用 free-page 数据源详情，用于关联列表回填 code / name 与标记 stale。
 * <p>
 * 失败不阻塞知识域的关联查询：业务错误视为「数据源不存在」，网络异常视为「暂时不可达」，
 * 调用方据此区分 `missing` / `unreachable`。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataSourceMetaClient {

    private static final String PAGE_SERVICE = "http://free-page";

    private final RestTemplate loadBalancedRestTemplate;
    private final ObjectMapper objectMapper;

    public FetchedDataSource fetch(Long dataSourceId) {
        return resolve(dataSourceId).value();
    }

    public MetaResolution<FetchedDataSource> resolve(Long dataSourceId) {
        if (dataSourceId == null) {
            return MetaResolution.notFound();
        }
        String url = UriComponentsBuilder
                .fromHttpUrl(PAGE_SERVICE + "/api/dataSources/detail")
                .queryParam("id", dataSourceId)
                .encode()
                .toUriString();
        try {
            String body = loadBalancedRestTemplate.getForObject(url, String.class);
            if (body == null || body.isBlank()) {
                return MetaResolution.unavailable();
            }
            JsonNode root = objectMapper.readTree(body);
            if (root.path("code").asInt(-1) != 0) {
                log.debug("free-page dataSource detail returned business error: id={}, code={}, message={}",
                        dataSourceId, root.path("code").asInt(-1), root.path("message").asText(""));
                return MetaResolution.notFound();
            }
            JsonNode data = root.path("data");
            if (!data.isObject()) {
                return MetaResolution.notFound();
            }
            return MetaResolution.ok(new FetchedDataSource(dataSourceId,
                    textOrNull(data.get("code")),
                    textOrNull(data.get("name"))));
        } catch (RestClientException e) {
            log.warn("free-page dataSource detail 调用失败: id={}, error={}", dataSourceId, e.getMessage());
            return MetaResolution.unavailable();
        } catch (Exception e) {
            log.warn("free-page dataSource detail 响应解析失败: id={}, error={}", dataSourceId, e.getMessage());
            return MetaResolution.unavailable();
        }
    }

    private String textOrNull(JsonNode node) {
        return node == null || node.isNull() || !node.isValueNode() ? null : node.asText();
    }

    public record FetchedDataSource(Long id, String code, String name) {
    }
}
