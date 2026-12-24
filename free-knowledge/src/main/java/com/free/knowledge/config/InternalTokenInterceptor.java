package com.free.knowledge.config;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@Slf4j
@Component
@RequiredArgsConstructor
public class InternalTokenInterceptor implements HandlerInterceptor {

    public static final String HEADER = "X-Internal-Token";

    private final KnowledgeProperties properties;

    /**
     * 启动自检：token 为空时 /internal/** 会全部 1002，free-ai 的
     * 参考页面 / 知识引用 / 指标解析会静默降级为空 —— 页面质量会明显变差却看不出原因。
     * 在这里打一条 WARN，让「服务启动日志里就能看到」。（用 scripts/run-knowledge-dev.ps1
     * 启动会加载仓库根 .env；IDE 运行配置常常不带 KNOWLEDGE_INTERNAL_TOKEN。）
     */
    @PostConstruct
    void warnIfTokenMissing() {
        String token = properties.getInternal().getToken();
        if (token == null || token.isBlank()) {
            log.warn("knowledge.internal.token 未配置：/internal/** 将拒绝全部请求（1002），"
                    + "free-ai 会拿不到参考页面/知识引用/指标定义，生成质量会明显下降；"
                    + "请用 scripts/run-knowledge-dev.ps1 启动（它会加载仓库根 .env）");
        }
    }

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
