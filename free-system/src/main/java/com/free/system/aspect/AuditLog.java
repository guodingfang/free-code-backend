package com.free.system.aspect;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 审计日志注解
 * 标注在 Service 方法上，AOP 自动记录操作日志
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AuditLog {

    /**
     * 动作码（如 CREATE_USER）
     */
    String action();

    /**
     * 动作中文标签
     */
    String actionLabel();

    /**
     * 目标类型（如 user/page/role）
     */
    String targetType() default "";

    /**
     * 目标 ID SpEL 表达式（如 #id）
     */
    String targetId() default "";

    /**
     * 详情 SpEL 表达式（如 #dto.target），为空则不记录。
     * 不要把密码等敏感字段放进来。
     */
    String detail() default "";
}
