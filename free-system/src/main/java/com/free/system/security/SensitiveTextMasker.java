package com.free.system.security;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 审计日志脱敏：对 token / secret / password / authorization / api-key 等键值打码。
 * 只处理明文字段，不改变业务数据。
 */
public final class SensitiveTextMasker {

    private static final Pattern SECRET_PAIR = Pattern.compile(
            "(?i)\\b(token|secret|password|passwd|authorization|api[-_]?key)\\b\\s*[:=]\\s*((?:Bearer\\s+)?(?:\"[^\"]*\"|'[^']*'|[^,;\\s}]+))");

    private SensitiveTextMasker() {
    }

    public static String mask(String text) {
        if (text == null || text.isBlank()) {
            return text;
        }
        Matcher matcher = SECRET_PAIR.matcher(text);
        StringBuffer buffer = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(buffer,
                    Matcher.quoteReplacement(matcher.group(1) + "=***"));
        }
        matcher.appendTail(buffer);
        return buffer.toString();
    }
}
