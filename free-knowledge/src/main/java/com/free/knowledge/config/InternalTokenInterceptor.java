package com.free.knowledge.config;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * /internal/** 凭证校验。
 * <p>
 * 内部接口不经网关（compose 里业务服务只 expose），但仍必须校验 {@code X-Internal-Token}：
 * 一旦配置为空，全部拒绝——默认放行会让内部接口在内网里裸奔。
 */
@Component
@RequiredArgsConstructor
public class InternalTokenInterceptor implements HandlerInterceptor {

    public static final String HEADER = "X-Internal-Token";

    private final KnowledgeProperties properties;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String expected = properties.getInternal().getToken();
        if (expected == null || expected.isBlank()) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "内部接口未启用：knowledge.internal.token 未配置");
        }
        String provided = request.getHeader(HEADER);
        if (provided == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "内部凭证无效");
        }
        return true;
    }
}
