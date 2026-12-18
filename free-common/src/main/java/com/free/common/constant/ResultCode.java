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
    /**
     * 权限缓存未同步：{@code sys:perm:{userId}} 未命中（TTL 2h，只在登录 / {@code GET /auth/user} 时写入）。
     * 前端应引导重新登录刷新权限快照 —— 重新登录后仍有问题才会落到 {@link #NO_PERMISSION}。
     */
    FORBIDDEN(1003, "权限未同步，请重新登录"),
    /**
     * 确实没有该权限：功能权限码缺失（{@code @RequirePerm}）或资源级 ACL 拒绝。
     * 重新登录无用，前端应提示联系管理员分配，不要引导重登。
     */
    NO_PERMISSION(1004, "无该功能权限"),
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
    /** OCR 未启用 / 未配置 base-url / 引擎未就绪：前端应禁用扫描件与图片入口，不要引导重试 */
    OCR_UNAVAILABLE(1203, "OCR 不可用"),
    /** OCR 上游请求失败（超时、5xx、限流、响应解析失败）：可重试 */
    OCR_UPSTREAM(1204, "OCR 上游请求失败"),
    /** 语雀未启用 / 未配置 base-url、cookie、host-allowlist：前端应禁用入口，不要引导重试 */
    YUQUE_UNAVAILABLE(1205, "语雀不可用"),
    /** 语雀上游请求失败（Cookie 过期、限流、超时、响应解析失败）：可重试 */
    YUQUE_UPSTREAM(1206, "语雀上游请求失败"),
    /** 按「模块 slug + 路径」访问页面时，slug 没有对应模块 */
    MODULE_SLUG_NOT_FOUND(1404, "模块不存在"),
    /** 模块存在，但该路径下没有页面（老链接请改用 /<pageId>） */
    PAGE_PATH_NOT_FOUND(1405, "该路径没有对应页面"),
    /** 保存路径时页面还没归属模块：没有模块就没有 /<模块>/<路径> 这种 URL */
    PAGE_PATH_REQUIRES_MODULE(1406, "配置访问路径前请先归属模块"),
    /** 同一模块内路径（规范化后）重复 */
    PAGE_PATH_DUPLICATED(1407, "访问路径已被占用"),
    /** 模块 slug 重复 */
    MODULE_SLUG_DUPLICATED(1408, "模块 slug 已存在"),
    SYSTEM_ERROR(5000, "服务端未知异常");

    private final int code;
    private final String message;
}
