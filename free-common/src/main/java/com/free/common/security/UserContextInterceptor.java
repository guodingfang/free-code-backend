package com.free.common.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 从 Gateway 注入的请求头中提取用户信息，设置到 UserContext
 */
public class UserContextInterceptor implements HandlerInterceptor {

    private static final String HEADER_USER_ID = "X-User-Id";
    private static final String HEADER_USERNAME = "X-Username";
    private static final String HEADER_JTI = "X-Token-Jti";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String uid = request.getHeader(HEADER_USER_ID);
        String uname = request.getHeader(HEADER_USERNAME);
        String tokenJti = request.getHeader(HEADER_JTI);
        if (uid != null && !uid.isEmpty()) {
            try {
                UserContext.set(Long.parseLong(uid), uname, tokenJti);
            } catch (NumberFormatException ignored) {
            }
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
    }
}
