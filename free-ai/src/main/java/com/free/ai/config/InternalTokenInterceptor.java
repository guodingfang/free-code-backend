package com.free.ai.config;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/**
 * {@code /internal/**} 凭证校验。
 * <p>
 * 内部接口不经网关（业务服务只 expose），但仍必须校验 {@code X-Internal-Token}：
 * 一旦配置为空就**全部拒绝** —— 默认放行会让内部接口在内网里裸奔。
 *
 * <h3>为什么沿用 knowledge 的 token 而不是新建一个</h3>
 * 同一个部署里，服务间内部调用的凭证是同一把（free-page 调 knowledge 用的就是它）。
 * 新建一个只会多一个要同步的环境变量，而漏配的表现是"回调静默失效"——
 * 那种失败看起来像"没人发布页面"，极难排查。
 */
@Component
public class InternalTokenInterceptor implements HandlerInterceptor {

    public static final String HEADER = "X-Internal-Token";

    private final String expected;

    public InternalTokenInterceptor(
            @Value("${ai.internal.token:${knowledge.internal.token:}}") String expected) {
        this.expected = expected == null ? "" : expected.trim();
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) {
        if (expected.isEmpty()) {
            throw new BusinessException(ResultCode.UNAUTHORIZED,
                    "内部接口未启用：ai.internal.token / knowledge.internal.token 均未配置");
        }
        String provided = request.getHeader(HEADER);
        if (provided == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "内部凭证无效");
        }
        return true;
    }

    /** 供配置类判断"要不要挂这个拦截器"（token 为空时挂了也没用，只是换个地方报错） */
    public boolean enabled() {
        return !expected.isEmpty();
    }

    private static final Pattern INTERNAL_PATH = Pattern.compile("^/internal/.*");

    public boolean matches(String path) {
        return path != null && INTERNAL_PATH.matcher(path).matches();
    }
}
