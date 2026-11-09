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
    /** 资源正被其它操作占用（如同一 Confluence 空间已有同步任务） */
    CONFLICT(1103, "资源冲突 / 正在处理"),
    BUSINESS_ERROR(1200, "业务校验失败"),
    /** Confluence 未启用 / 未配置 base-url、token、host-allowlist：前端应禁用入口，不要引导重试 */
    CONFLUENCE_UNAVAILABLE(1201, "Confluence 不可用"),
    /** Confluence 上游请求失败（401/403/404、超时、页面无正文、响应解析失败）：可重试 */
    CONFLUENCE_UPSTREAM(1202, "Confluence 上游请求失败"),
    SYSTEM_ERROR(5000, "服务端未知异常");

    private final int code;
    private final String message;
}
