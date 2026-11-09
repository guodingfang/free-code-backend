package com.free.common.exception;

import com.free.common.constant.ResultCode;
import com.free.common.core.R;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.util.stream.Collectors;

/**
 * 全局异常处理器
 * HTTP 状态码统一 200，业务成败看 code
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleBusinessException(BusinessException e) {
        log.warn("业务异常: code={}, message={}", e.getCode(), e.getMessage());
        return R.fail(e.getCode(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleValidationException(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining(", "));
        log.warn("参数校验失败: {}", message);
        return R.fail(ResultCode.PARAM_ERROR, message);
    }

    @ExceptionHandler(BindException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleBindException(BindException e) {
        String message = e.getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining(", "));
        log.warn("参数绑定失败: {}", message);
        return R.fail(ResultCode.PARAM_ERROR, message);
    }

    /**
     * 请求体 JSON 解析失败（类型不匹配、格式错误等）
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleHttpMessageNotReadable(HttpMessageNotReadableException e) {
        String message = "请求参数格式错误";
        Throwable cause = e.getCause();
        if (cause != null) {
            String causeMsg = cause.getMessage();
            if (causeMsg != null && causeMsg.contains("Cannot deserialize")) {
                // 提取 Jackson 的具体错误信息
                int idx = causeMsg.indexOf("\n at ");
                message = idx > 0 ? causeMsg.substring(0, idx) : causeMsg;
            }
        }
        log.warn("请求体解析失败: {}", message);
        return R.fail(ResultCode.PARAM_ERROR, message);
    }

    /**
     * 请求参数类型不匹配（如期望 Long 传了 String）
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        String name = e.getName();
        String requiredType = e.getRequiredType() != null ? e.getRequiredType().getSimpleName() : "未知";
        String message = String.format("参数 '%s' 类型错误，需要 %s 类型", name, requiredType);
        log.warn("参数类型不匹配: {}", message);
        return R.fail(ResultCode.PARAM_ERROR, message);
    }

    /**
     * 缺少必需的请求参数
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleMissingParam(MissingServletRequestParameterException e) {
        String message = String.format("缺少必需参数: '%s'", e.getParameterName());
        log.warn("缺少参数: {}", message);
        return R.fail(ResultCode.PARAM_ERROR, message);
    }

    /**
     * HTTP 方法不支持
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        String message = String.format("不支持 %s 请求方式", e.getMethod());
        log.warn("方法不支持: {}", message);
        return R.fail(ResultCode.PARAM_ERROR, message);
    }

    /**
     * 上传文件超过容器 / multipart 配置上限
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleMaxUploadSize(MaxUploadSizeExceededException e) {
        log.warn("上传文件超过大小上限: {}", e.getMessage());
        return R.fail(ResultCode.PARAM_ERROR, "上传文件超过大小上限");
    }

    /**
     * multipart 请求缺少必需的 part（如 file）
     */
    @ExceptionHandler(MissingServletRequestPartException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleMissingPart(MissingServletRequestPartException e) {
        String message = String.format("缺少上传参数: '%s'", e.getRequestPartName());
        log.warn("缺少 multipart part: {}", message);
        return R.fail(ResultCode.PARAM_ERROR, message);
    }

    /**
     * 其它 multipart 解析失败（编码错误、请求体损坏等）
     */
    @ExceptionHandler(MultipartException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleMultipart(MultipartException e) {
        log.warn("multipart 请求解析失败: {}", e.getMessage());
        return R.fail(ResultCode.PARAM_ERROR, "上传请求格式错误");
    }

    /**
     * Content-Type 不支持（例如上传接口未使用 multipart/form-data）
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException e) {
        String message = "不支持的 Content-Type: " + e.getContentType();
        log.warn(message);
        return R.fail(ResultCode.PARAM_ERROR, message);
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleException(Exception e) {
        log.error("系统异常", e);
        return R.fail(ResultCode.SYSTEM_ERROR);
    }
}
