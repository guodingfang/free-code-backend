package com.free.system.aspect;

import com.free.system.mapper.SysLogMapper;
import com.free.system.model.entity.SysLog;
import com.free.common.security.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;

/**
 * 审计日志切面
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class AuditAspect {

    private final SysLogMapper logMapper;
    private final ExpressionParser parser = new SpelExpressionParser();

    @Around("@annotation(auditLog)")
    public Object around(ProceedingJoinPoint joinPoint, AuditLog auditLog) throws Throwable {
        Object result = joinPoint.proceed();

        try {
            SysLog sysLog = new SysLog();
            sysLog.setOperator(UserContext.getUsername());
            sysLog.setAction(auditLog.action());
            sysLog.setActionLabel(auditLog.actionLabel());
            sysLog.setTargetType(auditLog.targetType());
            sysLog.setIp(getClientIp());
            sysLog.setCreatedAt(LocalDateTime.now());

            // 解析 targetId SpEL
            if (!auditLog.targetId().isEmpty()) {
                try {
                    EvaluationContext ctx = new StandardEvaluationContext();
                    // 将方法参数绑定到 SpEL 上下文
                    String[] paramNames = ((org.aspectj.lang.reflect.MethodSignature)
                            joinPoint.getSignature()).getParameterNames();
                    Object[] args = joinPoint.getArgs();
                    for (int i = 0; i < paramNames.length; i++) {
                        ((StandardEvaluationContext) ctx).setVariable(paramNames[i], args[i]);
                    }
                    Object targetIdValue = parser.parseExpression(auditLog.targetId()).getValue(ctx);
                    sysLog.setTargetId(targetIdValue != null ? targetIdValue.toString() : null);
                } catch (Exception e) {
                    log.warn("解析审计 targetId SpEL 失败: {}", e.getMessage());
                }
            }

            logMapper.insert(sysLog);
        } catch (Exception e) {
            log.error("写入审计日志失败", e);
        }

        return result;
    }

    private String getClientIp() {
        try {
            ServletRequestAttributes attrs = (ServletRequestAttributes)
                    RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                HttpServletRequest request = attrs.getRequest();
                String ip = request.getHeader("X-Forwarded-For");
                if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
                    ip = request.getHeader("X-Real-IP");
                }
                if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
                    ip = request.getRemoteAddr();
                }
                return ip;
            }
        } catch (Exception ignored) {
        }
        return "unknown";
    }
}
