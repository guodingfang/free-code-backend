package com.free.page.util;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 页面「访问路径」与模块「slug」的规范化 / 校验。
 * <p>
 * 规范化规则必须与前端 {@code packages/utils/src/pagePath.ts} 的
 * {@code normalizePagePath} **逐字一致**，否则同一个地址在两端算出不同的 path_norm，
 * 唯一索引与查询就会错位：
 * <pre>
 * trim → toLowerCase → 合并连续 '/' → 去首尾 '/'
 * </pre>
 * 规范化只用于比较与索引；{@code path} 原文里的 {@code Positon-overview} 大写照样保留。
 * <p>
 * 模块 slug 由后端权威生成（{@code newEnergyShaanxi} → {@code new-energy-shaanxi}），
 * 前端不做 kebab ↔ 驼峰转换，避免两处规则漂移。
 */
public final class PagePathSupport {

    /** 与 pg_page.path / path_norm 的列宽一致 */
    public static final int MAX_PATH_LENGTH = 255;
    /** 与 pg_module.slug 的列宽一致 */
    public static final int MAX_SLUG_LENGTH = 120;

    /** 规范化后允许的字符：小写字母、数字、连字符、下划线、点、斜杠 */
    private static final Pattern ALLOWED_PATH = Pattern.compile("^[a-z0-9\\-_./]+$");
    private static final Pattern ALLOWED_SLUG = Pattern.compile("^[a-z0-9][a-z0-9\\-_]*$");
    private static final Pattern REPEATED_SLASH = Pattern.compile("/{2,}");
    private static final Pattern EDGE_SLASH = Pattern.compile("^/+|/+$");
    private static final Pattern CAMEL_BOUNDARY = Pattern.compile("([a-z0-9])([A-Z])");
    private static final Pattern ACRONYM_BOUNDARY = Pattern.compile("([A-Z]+)([A-Z][a-z])");
    private static final Pattern REPEATED_DASH = Pattern.compile("-{2,}");
    private static final Pattern EDGE_DASH = Pattern.compile("^-+|-+$");

    private PagePathSupport() {
    }

    /**
     * 规范化：{@code trim → 小写 → 合并连续斜杠 → 去首尾斜杠}。
     * 空 / null 一律返回空串（表示「未配置路径」）。
     */
    public static String normalize(String raw) {
        return displayPath(raw).toLowerCase(Locale.ROOT);
    }

    /**
     * 展示用的路径：{@code trim → 合并连续斜杠 → 去首尾斜杠}，**保留大小写**。
     * <p>
     * 落库的 {@code path} 用它（原始拼写，如 {@code Positon-overview}），
     * {@code path_norm} 再对它小写化。这样「把用户输入原样展示」与「大小写不敏感匹配」
     * 两者都成立，又不会把 {@code a//b}、{@code /home/} 这类脏输入带进链接。
     */
    public static String displayPath(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        value = REPEATED_SLASH.matcher(value).replaceAll("/");
        value = EDGE_SLASH.matcher(value).replaceAll("");
        return value;
    }

    /**
     * 规范化 + 校验，返回可直接写库的 {@code path_norm}。
     * <p>
     * 空值合法（未配置路径）；非空时长度 1–255、只允许 {@code a-z0-9 - _ . /}，
     * 且不允许 {@code .} / {@code ..} 段（防路径穿越）。
     *
     * @return 规范化后的路径，空串表示清空路径
     */
    public static String normalizeAndValidate(String raw) {
        String normalized = normalize(raw);
        if (normalized.isEmpty()) {
            return "";
        }
        if (normalized.length() > MAX_PATH_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "访问路径最长 " + MAX_PATH_LENGTH + " 个字符");
        }
        if (!ALLOWED_PATH.matcher(normalized).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "访问路径只能包含字母、数字、- _ . /");
        }
        for (String segment : normalized.split("/")) {
            if (".".equals(segment) || "..".equals(segment)) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "访问路径不能包含 . 或 .. 段");
            }
        }
        return normalized;
    }

    /**
     * 把模块 code 转成 URL 段：驼峰 / 下划线 / 空格 → kebab。
     *
     * @return kebab 形式的 slug；code 为空时返回 null
     */
    public static String slugFromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String value = code.trim()
                .replace('_', '-')
                .replace(' ', '-');
        // 驼峰边界：newEnergyShanxi → new-Energy-Shanxi；HTTPServer → HTTP-Server
        value = CAMEL_BOUNDARY.matcher(value).replaceAll("$1-$2");
        value = ACRONYM_BOUNDARY.matcher(value).replaceAll("$1-$2");
        value = value.toLowerCase(Locale.ROOT);
        value = REPEATED_DASH.matcher(value).replaceAll("-");
        value = EDGE_DASH.matcher(value).replaceAll("");
        return value.isEmpty() ? null : value;
    }

    /**
     * 校验并规范化模块 slug。
     *
     * @return 规范化后的 slug
     */
    public static String normalizeAndValidateSlug(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "模块 slug 不能为空");
        }
        String slug = raw.trim().toLowerCase(Locale.ROOT);
        if (slug.length() > MAX_SLUG_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "模块 slug 最长 " + MAX_SLUG_LENGTH + " 个字符");
        }
        if (!ALLOWED_SLUG.matcher(slug).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "模块 slug 只能包含小写字母、数字、- _，且以字母或数字开头");
        }
        return slug;
    }
}
