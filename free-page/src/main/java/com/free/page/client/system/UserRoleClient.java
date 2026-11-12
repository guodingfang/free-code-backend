package com.free.page.client.system;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * free-page → free-system 的用户角色查询，供页面 ACL 的 role 判定使用。
 * <p>
 * 60 秒缓存；失败返回空集合，按“无角色”处理，不阻塞页面请求。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserRoleClient {

    private static final String USER_ROLES_URL = "http://free-system/internal/users/roles";
    private static final long CACHE_TTL_MS = 60_000L;

    private final RestTemplate loadBalancedRestTemplate;
    private final Map<Long, CacheEntry> cache = new ConcurrentHashMap<>();

    @Value("${internal.token:}")
    private String internalToken;

    public Set<Long> roleIds(Long userId) {
        if (userId == null) {
            return Collections.emptySet();
        }
        long now = System.currentTimeMillis();
        CacheEntry cached = cache.get(userId);
        if (cached != null && cached.expiresAt() > now) {
            return cached.roleIds();
        }
        Set<Long> loaded = load(userId);
        cache.put(userId, new CacheEntry(loaded, now + CACHE_TTL_MS));
        if (cache.size() > 5_000) {
            cache.entrySet().removeIf(entry -> entry.getValue().expiresAt() <= now);
        }
        return loaded;
    }

    @SuppressWarnings("unchecked")
    private Set<Long> load(Long userId) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            if (internalToken != null && !internalToken.isBlank()) {
                headers.set("X-Internal-Token", internalToken);
            }
            Map<String, Object> body = loadBalancedRestTemplate.postForObject(
                    USER_ROLES_URL, new HttpEntity<>(Map.of("userId", userId), headers), Map.class);
            if (body == null || !(body.get("code") instanceof Number number) || number.intValue() != 0) {
                return Collections.emptySet();
            }
            Object data = body.get("data");
            if (!(data instanceof Map<?, ?> map)) {
                return Collections.emptySet();
            }
            Object roleIds = map.get("roleIds");
            if (!(roleIds instanceof List<?> list)) {
                return Collections.emptySet();
            }
            Set<Long> result = new HashSet<>();
            for (Object item : list) {
                Long id = parseLong(item);
                if (id != null) {
                    result.add(id);
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("查询用户角色失败，ACL role 按空处理: userId={}, error={}", userId, e.getMessage());
            return Collections.emptySet();
        }
    }

    private Long parseLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private record CacheEntry(Set<Long> roleIds, long expiresAt) {
    }
}
