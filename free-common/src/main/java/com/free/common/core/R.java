package com.free.common.core;

import com.free.common.constant.ResultCode;
import lombok.Data;

import java.io.Serializable;

/**
 * 统一响应体 ApiResponse
 * 对齐前端 HttpClient 解析格式 { code, data, message }
 */
@Data
public class R<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    private int code;
    private T data;
    private String message;

    private R() {}

    private R(int code, T data, String message) {
        this.code = code;
        this.data = data;
        this.message = message;
    }

    // ===== 成功 =====

    public static <T> R<T> ok() {
        return new R<>(ResultCode.SUCCESS.getCode(), null, ResultCode.SUCCESS.getMessage());
    }

    public static <T> R<T> ok(T data) {
        return new R<>(ResultCode.SUCCESS.getCode(), data, ResultCode.SUCCESS.getMessage());
    }

    public static <T> R<T> ok(T data, String message) {
        return new R<>(ResultCode.SUCCESS.getCode(), data, message);
    }

    // ===== 失败 =====

    public static <T> R<T> fail(ResultCode resultCode) {
        return new R<>(resultCode.getCode(), null, resultCode.getMessage());
    }

    public static <T> R<T> fail(int code, String message) {
        return new R<>(code, null, message);
    }

    public static <T> R<T> fail(ResultCode resultCode, String message) {
        return new R<>(resultCode.getCode(), null, message);
    }

    /**
     * 带数据的失败响应。
     * <p>
     * <b>为什么需要它</b>：有些"失败"要携带足以让前端正确提示的上下文 ——
     * 比如「这个页面已经是一道题了」必须告诉人它是**哪个 caseId**，
     * 否则人只看到一句 already_in_library，不知道去哪改。
     * <p>
     * 只塞进 message 也能用，但那是在拼字符串给人看；
     * 前端要拿它做跳转（跳到那道题）就必须是结构化字段。
     */
    public static <T> R<T> fail(ResultCode resultCode, String message, T data) {
        return new R<>(resultCode.getCode(), data, message);
    }
}
