package com.free.page.client.system;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 按用户 ID 批量解析当前用户名。
 * <p>
 * C 方案：业务表写入 author_id + author 快照；列表/详情展示时优先解析现名，
 * free-system 不可用或用户已删除时由调用方回退快照。
 * <p>
 * 性能约束：
 * <ul>
 *   <li>一次请求只发一次批量调用，禁止逐行查询；</li>
 *   <li>本地缓存 60s，命中时无网络开销；</li>
 *   <li>任何异常都降级为空结果，不阻塞页面/模板/组件列表。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserNameClient {

    private static final String USER_NAMES_URL = "http://free-system/internal/users/names";
    private static final long CACHE_TTL_MS = 60_000L;
    private static final int CACHE_MAX_SIZE = 5_000;
    private static final int BATCH_LIMIT = 200;

    private final RestTemplate loadBalancedRestTemplate;
    private final Map<Long, CacheEntry> cache = new ConcurrentHashMap<>();

    /** free-system /internal/** 的调用凭证；未配置时调用会被拒绝，按降级返回快照处理。 */
    @Value("${internal.token:}")
    private String internalToken;

    /**
     * 返回 id → 当前用户名。查询不到的用户不会出现在结果中，调用方应回退 author 快照。
     */
    public Map<Long, String> resolveNames(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyMap();
        }

        List<Long> distinctIds = userIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        if (distinctIds.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<Long, String> result = new HashMap<>();
        List<Long> missing = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Long id : distinctIds) {
            CacheEntry entry = cache.get(id);
            if (entry != null && entry.expiresAt > now) {
                result.put(id, entry.username);
            } else {
                missing.add(id);
            }
        }

        if (!missing.isEmpty()) {
            // 单次最多 200 个；超出时截断，剩余行回退快照，避免请求体过大
            List<Long> batch = missing.size() > BATCH_LIMIT ? missing.subList(0, BATCH_LIMIT) : missing;
            Map<Long, String> fetched = fetch(batch);
            long expiresAt = System.currentTimeMillis() + CACHE_TTL_MS;
            fetched.forEach((id, username) -> {
                cache.put(id, new CacheEntry(username, expiresAt));
                result.put(id, username);
            });
            evictIfNeeded();
        }

        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<Long, String> fetch(List<Long> ids) {
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            if (internalToken != null && !internalToken.isBlank()) {
                headers.set("X-Internal-Token", internalToken);
            }
            Map<String, Object> request = Map.of("ids", ids);
            Map<String, Object> body = loadBalancedRestTemplate.postForObject(
                    USER_NAMES_URL, new HttpEntity<>(request, headers), Map.class);
            if (body == null) {
                return Collections.emptyMap();
            }
            Object code = body.get("code");
            if (!(code instanceof Number) || ((Number) code).intValue() != 0) {
                log.warn("批量查询用户名称失败: code={}, message={}", code, body.get("message"));
                return Collections.emptyMap();
            }
            Object data = body.get("data");
            if (!(data instanceof List<?> list)) {
                return Collections.emptyMap();
            }

            Map<Long, String> names = new HashMap<>();
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    continue;
                }
                Long id = parseLong(map.get("id"));
                Object username = map.get("username");
                if (id != null && username != null) {
                    names.put(id, String.valueOf(username));
                }
            }
            return names;
        } catch (Exception e) {
            // 用户名解析是展示增强，失败只降级为快照，不能影响主流程
            log.warn("批量查询用户名称失败，展示回退名称快照: {}", e.getMessage());
            return Collections.emptyMap();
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

    private void evictIfNeeded() {
        if (cache.size() <= CACHE_MAX_SIZE) {
            return;
        }
        long now = System.currentTimeMillis();
        cache.entrySet().removeIf(entry -> entry.getValue().expiresAt <= now);
        if (cache.size() > CACHE_MAX_SIZE) {
            cache.clear();
        }
    }

    private record CacheEntry(String username, long expiresAt) {
    }
}
