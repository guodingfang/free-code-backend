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
}
