package com.free.page.client.system;

import com.free.common.security.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

/**
 * 读取 free-system 的系统设置。
 * <p>
 * bootstrap 是聚合读接口，settings 只是首屏的非关键数据；任何异常都降级为 {@code null}，
 * 由前端保留默认值，不能让系统设置拖垮页面打开。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SystemSettingsClient {

    private static final String SYSTEM_SETTINGS_URL = "http://free-system/api/system";

    private final RestTemplate loadBalancedRestTemplate;

    /**
     * 返回与 {@code GET /api/system} 的 data 完全一致的 Map；失败时返回 null。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getSettings() {
        try {
            // 透传网关注入的登录态，保持与直接调用 /api/system 相同的用户上下文
            HttpHeaders headers = new HttpHeaders();
            if (UserContext.getUserId() != null) {
                headers.set("X-User-Id", String.valueOf(UserContext.getUserId()));
            }
            if (UserContext.getUsername() != null) {
                headers.set("X-Username", UserContext.getUsername());
            }
            if (UserContext.getJti() != null) {
                headers.set("X-Token-Jti", UserContext.getJti());
            }
            Map<String, Object> body = loadBalancedRestTemplate.exchange(
                    SYSTEM_SETTINGS_URL, HttpMethod.GET, new HttpEntity<>(headers), Map.class
            ).getBody();
            if (body == null) {
                return null;
            }
            Object code = body.get("code");
            if (!(code instanceof Number) || ((Number) code).intValue() != 0) {
                log.warn("读取系统设置失败: code={}, message={}", code, body.get("message"));
                return null;
            }
            Object data = body.get("data");
            return data instanceof Map ? (Map<String, Object>) data : null;
        } catch (Exception e) {
            log.warn("读取系统设置失败，bootstrap 返回 settings=null: {}", e.getMessage());
            return null;
        }
    }
}
