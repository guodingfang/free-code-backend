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
 * 唯一的例外是<b>模板值</b>：键名敏感但值是 {@code {{ ... }}} 占位（如
 * {@code token: "{{ localStorage.getItem('token') }}" }）时保留该键。模板最终由浏览器
 * 运行时解析，服务端返回的只是占位文本，本身不含任何凭据；若一并删除，前端将永远拿不到
 * 这个请求头，鉴权请求也就发不出去。
 * <p>
 * {@code dev} 环境整体关闭脱敏（见 {@link #sanitize(Object, boolean)}）：本地联调要用真实
 * token，工作副本也不对外。注意 {@code /api/pages/published?env=dev} 在网关仍是匿名可读，
 * 因此 dev 数据里不要放生产凭据。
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
     * <p>
     * 键名敏感但值是模板占位（见 {@link #isTemplateValue}）时保留，其余命中键整键删除。
     */
    public static Object sanitize(Object value) {
        return sanitize(value, true);
    }

    /**
     * 带开关的脱敏：{@code redactSensitiveKeys=false} 时只做深拷贝、不删任何键。
     * <p>
     * 仅 {@code dev} 环境传 {@code false}——本地联调需要下发给前端真实 token。
     */
    public static Object sanitize(Object value, boolean redactSensitiveKeys) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (redactSensitiveKeys && isSensitive(key) && !isTemplateValue(entry.getValue())) {
                    continue;
                }
                copy.put(key, sanitize(entry.getValue(), redactSensitiveKeys));
            }
            return copy;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> copy = new ArrayList<>(collection.size());
            for (Object item : collection) {
                copy.add(sanitize(item, redactSensitiveKeys));
            }
            return copy;
        }
        if (value instanceof Object[] array) {
            List<Object> copy = new ArrayList<>(array.length);
            for (Object item : array) {
                copy.add(sanitize(item, redactSensitiveKeys));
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
        return sanitizeMap(map, true);
    }

    /**
     * Map 版本的脱敏，{@code redactSensitiveKeys=false} 时只做深拷贝。
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> sanitizeMap(Map<String, Object> map, boolean redactSensitiveKeys) {
        return map == null ? null : (Map<String, Object>) sanitize(map, redactSensitiveKeys);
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

    /**
     * 字符串值里带 {@code {{ ... }}} 占位即视为模板。
     * <p>
     * 这类值由浏览器端解析（如 {@code {{ localStorage.getItem('token') }}}），
     * 服务端下发的是占位文本而非凭据，可以安全保留；非字符串值一律按字面量处理。
     */
    public static boolean isTemplateValue(Object value) {
        if (!(value instanceof CharSequence text)) {
            return false;
        }
        String raw = text.toString();
        return raw.contains("{{") && raw.contains("}}");
    }
}
