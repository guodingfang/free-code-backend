package com.free.page.client.knowledge;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.page.model.document.PageSchemaDoc;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 页面发布后回调 free-knowledge 重建页面逻辑索引。
 * <p>
 * 失败只告警（fail-open）：知识索引是派生数据，不能因为知识服务不可用导致发布失败。
 * 未配置 {@code knowledge.internal.token} 时直接跳过——free-knowledge 的空凭证策略是拒绝所有请求。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeIndexClient {

    private static final String INDEX_URL =
            "http://free-knowledge/internal/knowledge/pages/index";

    private final RestTemplate loadBalancedRestTemplate;
    private final ObjectMapper objectMapper;

    @Value("${knowledge.internal.token:}")
    private String internalToken;

    public void indexPage(Long pageId, String pageName, Long moduleId,
                          PageSchemaDoc schema, Integer version) {
        if (internalToken == null || internalToken.isBlank() || pageId == null || schema == null) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("pageId", pageId);
            payload.put("version", version);
            payload.put("pageName", pageName);
            payload.put("moduleId", moduleId);
            payload.put("schema", objectMapper.convertValue(schema,
                    new TypeReference<Map<String, Object>>() {
                    }));

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("X-Internal-Token", internalToken);

            Map<?, ?> body = loadBalancedRestTemplate.exchange(INDEX_URL, HttpMethod.POST,
                    new HttpEntity<>(payload, headers), Map.class).getBody();
            Object code = body == null ? null : body.get("code");
            if (!(code instanceof Number) || ((Number) code).intValue() != 0) {
                log.warn("页面索引回调失败: pageId={}, code={}", pageId, code);
            }
        } catch (Exception e) {
            log.warn("页面索引回调异常，忽略: pageId={}, error={}", pageId, e.getMessage());
        }
    }
}
