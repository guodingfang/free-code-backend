package com.free.page.util;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import org.springframework.util.StringUtils;

import java.util.regex.Pattern;

/**
 * 页面版本号（语义化 1.0.x）规则。
 * <p>
 * 历史数据是整数（14），迁移时按补丁位平移为 {@code 1.0.14}；新建页面从 {@link #INITIAL}
 * 开始，发布时默认只升补丁位。主/次版本只能显式传入，不自动升。
 * <p>
 * 兼容策略：从库/旧调用方读到纯数字（{@code 14} / {@code "14"}）时按 {@link #normalize(String)}
 * 转成 {@code 1.0.14}，展示与比较都不受整数遗留影响。
 */
public final class PageVersionSupport {

    /** 新建页面 / 复制页面的初始版本（产品要求首发 1.0.0）。 */
    public static final String INITIAL = "1.0.0";

    public static final int MAX_LENGTH = 20;

    private static final Pattern SEMVER = Pattern.compile("^\\d+\\.\\d+\\.\\d+$");
    private static final Pattern LEGACY_INT = Pattern.compile("^\\d+$");

    private PageVersionSupport() {
    }

    /**
     * 归一：语义化版本原样返回；纯数字按「旧版补丁号」平移为 1.0.N；空值返回初始版本。
     * 空值 / 脏值走初始版本只在「当前版本」读取时用 —— 显式传入的版本请用
     * {@link #requireExplicit(String)}，避免把用户的错误输入悄悄改成 1.0.0。
     */
    public static String normalize(String raw) {
        if (!StringUtils.hasText(raw)) {
            return INITIAL;
        }
        String value = raw.trim();
        if (SEMVER.matcher(value).matches()) {
            if (value.length() > MAX_LENGTH) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "版本号长度不能超过 " + MAX_LENGTH + " 个字符");
            }
            return value;
        }
        if (LEGACY_INT.matcher(value).matches()) {
            String migrated = "1.0." + value;
            if (migrated.length() > MAX_LENGTH) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "版本号长度不能超过 " + MAX_LENGTH + " 个字符");
            }
            return migrated;
        }
        return INITIAL;
    }

    /** publish 显式传入的版本号必须满足 1.0.x（不能是纯数字）。 */
    public static String requireExplicit(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "版本号不能为空");
        }
        String value = raw.trim();
        if (!SEMVER.matcher(value).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "版本号格式必须是 主.次.补丁（如 1.0.14）: " + value);
        }
        if (value.length() > MAX_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "版本号长度不能超过 " + MAX_LENGTH + " 个字符");
        }
        return value;
    }

    /**
     * deploy / rollback 用：接受语义化版本，也兼容旧前端回传的整数（14 → 1.0.14）。
     */
    public static String requireLookup(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "版本号不能为空");
        }
        String value = raw.trim();
        if (SEMVER.matcher(value).matches()) {
            return value;
        }
        if (LEGACY_INT.matcher(value).matches()) {
            return "1.0." + value;
        }
        throw new BusinessException(ResultCode.PARAM_ERROR,
                "版本号格式必须是 主.次.补丁（如 1.0.14）: " + value);
    }

    /** 补丁位 +1：1.0.14 → 1.0.15；历史整数先归一；空值从 1.0.0 开始。 */
    public static String bumpPatch(String current) {
        String value = normalize(current);
        String[] parts = value.split("\\.");
        long patch;
        try {
            patch = Long.parseLong(parts[2]) + 1;
        } catch (NumberFormatException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "版本号无法自增，请手动传入合法版本号: " + current);
        }
        String next = parts[0] + "." + parts[1] + "." + patch;
        if (next.length() > MAX_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "版本号长度不能超过 " + MAX_LENGTH + " 个字符");
        }
        return next;
    }

    public static boolean isSemver(String value) {
        return value != null && SEMVER.matcher(value.trim()).matches();
    }
}
