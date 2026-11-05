package com.free.system.model.enums;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;

import java.util.Locale;

/**
 * 菜单类型。
 * <p>
 * {@code catalog} 只做分组（通常有子节点、不对应路由）；{@code menu} 对应前端路由；
 * {@code button} 是按钮级权限点，用于权限码分配。
 * <p>
 * 历史数据用数字存储（1=菜单，2=按钮），V11 迁移为字符串；接口层仍兼容这两个旧值，
 * 便于前端滚动升级。
 */
public enum MenuType {

    CATALOG("catalog"),
    MENU("menu"),
    BUTTON("button");

    private final String code;

    MenuType(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    /**
     * 归一化请求值。
     *
     * @param value        请求中的 type；null / 空白时返回 defaultValue
     * @param defaultValue 缺省值；传 null 表示「未传，不修改」
     * @return catalog / menu / button，或 defaultValue
     */
    public static String normalize(String value, String defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "catalog" -> CATALOG.code;
            case "menu", "1" -> MENU.code;
            case "button", "2" -> BUTTON.code;
            default -> throw new BusinessException(ResultCode.PARAM_ERROR,
                    "菜单类型不支持: " + value + "，可选值 catalog / menu / button");
        };
    }
}
