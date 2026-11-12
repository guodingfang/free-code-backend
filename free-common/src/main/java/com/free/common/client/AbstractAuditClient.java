package com.free.common.client;

import com.free.common.security.UserContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 写入 free-system 审计日志，失败只告警，不影响业务。
 */
@Slf4j
public abstract class AbstractAuditClient {

    private static final String AUDIT_URL = "http://free-system/internal/audit/log";

    private final RestTemplate restTemplate;
    private final String internalToken;

    protected AbstractAuditClient(RestTemplate restTemplate, String internalToken) {
        this.restTemplate = restTemplate;
        this.internalToken = internalToken;
    }

    public void record(String action, String label, String targetType, Object targetId, String detail) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            if (internalToken != null && !internalToken.isBlank()) {
                headers.set("X-Internal-Token", internalToken);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("action", action);
            body.put("actionLabel", label);
            body.put("targetType", targetType);
            body.put("targetId", targetId == null ? null : String.valueOf(targetId));
            body.put("detail", detail);
            body.put("operatorId", UserContext.getUserId());
            body.put("operator", UserContext.getUsername());
            body.put("ip", "internal");
            restTemplate.postForObject(AUDIT_URL, new HttpEntity<>(body, headers), Map.class);
        } catch (Exception e) {
            log.warn("写入审计日志失败: action={}, target={}, error={}", action, targetId, e.getMessage());
        }
    }
}
