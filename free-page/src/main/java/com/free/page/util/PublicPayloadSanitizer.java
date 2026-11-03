package com.free.page.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 公开接口的敏感键脱敏工具。
 * <p>
 * 只做「键名级」过滤：递归遍历 Map / Collection，命中敏感片段的键整键删除，
 * 其余值原样复制。无法识别硬编码在值里的密钥——因此不要在公开字段里存放凭据。
 * <p>
 * 用于数据源 {@code headers} / {@code interceptors} 与模块 {@code envs} / {@code interceptors}。
 * 变量 {@code value}、数据源 {@code params} / {@code body} / {@code result} / {@code mockData}
 * 按既定决策不脱敏。
 */
public final class PublicPayloadSanitizer {

    private static final List<String> SENSITIVE_FRAGMENTS = List.of(
            "authorization",
            "cookie",
            "token",
            "api-key",
            "apikey",
            "secret",
            "password",
            "credential"
    );

    private PublicPayloadSanitizer() {
    }

    /**
     * 深拷贝并移除敏感键；命中键不区分大小写。
     */
    public static Object sanitize(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (isSensitive(key)) {
                    continue;
                }
                copy.put(key, sanitize(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> copy = new ArrayList<>(collection.size());
            for (Object item : collection) {
                copy.add(sanitize(item));
            }
            return copy;
        }
        if (value instanceof Object[] array) {
            List<Object> copy = new ArrayList<>(array.length);
            for (Object item : array) {
                copy.add(sanitize(item));
            }
            return copy;
        }
        return value;
    }

    /**
     * Map 版本的脱敏，省去调用方强制转换。
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> sanitizeMap(Map<String, Object> map) {
        return map == null ? null : (Map<String, Object>) sanitize(map);
    }

    /**
     * 键名转小写后包含任一敏感片段即视为敏感。
     */
    public static boolean isSensitive(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        String normalized = key.toLowerCase();
        return SENSITIVE_FRAGMENTS.stream().anyMatch(normalized::contains);
    }
}
