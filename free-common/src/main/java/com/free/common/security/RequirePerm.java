package com.free.common.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 权限校验注解
 * 标注在 Controller 方法上，校验当前用户是否拥有指定权限码
 * admin 角色拥有 "*" 权限码，可访问所有接口
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RequirePerm {

    /**
     * 需要的权限码（如 "users", "pages", "settings"）
     */
    String value();
}
