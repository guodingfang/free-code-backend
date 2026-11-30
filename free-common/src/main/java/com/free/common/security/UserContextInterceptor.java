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
        // 评测流量标记：只读头，不做校验。缺失即为真实用户流量。
        EvalContext.set(request.getHeader(EvalContext.HEADER_EVAL_RUN_ID));
        // 上游追踪 id：Agent 传自己的 runId 过来，采用率上报靠它精确命中这一次生成
        TraceContext.set(request.getHeader(TraceContext.HEADER_TRACE_ID));
        // 规则注入开关：X-Lessons=off 时整层不注入。用于"关掉之后行为必须回到基线"这条验收
        LessonContext.set(request.getHeader(LessonContext.HEADER_LESSONS));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
        EvalContext.clear();
        TraceContext.clear();
        LessonContext.clear();
    }
}
