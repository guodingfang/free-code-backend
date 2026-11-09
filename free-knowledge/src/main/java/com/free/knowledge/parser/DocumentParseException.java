package com.free.knowledge.parser;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;

/**
 * 文档解析失败。统一映射为 1001，避免损坏文件落入 5000。
 */
public class DocumentParseException extends BusinessException {

    public DocumentParseException(String message) {
        super(ResultCode.PARAM_ERROR, message);
    }

    public DocumentParseException(int code, String message) {
        super(code, message);
    }

    public static DocumentParseException unsupported(String message) {
        return new DocumentParseException(message);
    }

    public static DocumentParseException invalid(String message) {
        return new DocumentParseException(message);
    }

    /**
     * 文件本身是合法格式，但无法提取正文（扫描件 / 空文档）。
     */
    public static DocumentParseException empty(String message) {
        return new DocumentParseException(ResultCode.BUSINESS_ERROR.getCode(), message);
    }
}
