package com.free.system.config;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * /internal/** 凭证校验。
 * <p>
 * 内部接口不经网关（compose 里业务服务只 expose），但仍必须校验 {@code X-Internal-Token}：
 * 一旦配置为空，全部拒绝——默认放行会让内部接口在内网里裸奔。
 * <p>
 * 调用方（如 free-page 的 {@code UserNameClient}）在请求头带同一个凭证，
 * 由 {@code internal.token} / {@code INTERNAL_TOKEN} 配置。
 */
@Component
public class InternalTokenInterceptor implements HandlerInterceptor {

    public static final String HEADER = "X-Internal-Token";

    private final String expectedToken;

    public InternalTokenInterceptor(@Value("${internal.token:}") String expectedToken) {
        this.expectedToken = expectedToken;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (expectedToken == null || expectedToken.isBlank()) {
            throw new BusinessException(ResultCode.UNAUTHORIZED,
                    "内部接口未启用：internal.token 未配置");
        }
        String provided = request.getHeader(HEADER);
        if (provided == null || !MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "内部凭证无效");
        }
        return true;
    }
}
