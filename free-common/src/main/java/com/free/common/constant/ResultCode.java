package com.free.common.constant;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 业务状态码枚举
 * 对齐设计文档 4.9 统一响应/业务码
 */
@Getter
@AllArgsConstructor
public enum ResultCode {

    SUCCESS(0, "成功"),
    PARAM_ERROR(1001, "参数校验失败"),
    UNAUTHORIZED(1002, "未认证 / token 无效或过期"),
    FORBIDDEN(1003, "无权限"),
    NOT_FOUND(1100, "资源不存在"),
    ALREADY_EXISTS(1101, "资源已存在"),
    REFERENCE_CONFLICT(1102, "存在关联引用"),
    BUSINESS_ERROR(1200, "业务校验失败"),
    SYSTEM_ERROR(5000, "服务端未知异常");

    private final int code;
    private final String message;
}
