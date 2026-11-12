package com.free.system.aspect;

import com.free.system.mapper.SysLogMapper;
import com.free.system.model.entity.SysLog;
import com.free.common.security.UserContext;
import com.free.system.security.SensitiveTextMasker;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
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
            sysLog.setOperatorId(UserContext.getUserId());
            sysLog.setOperator(UserContext.getUsername());
            sysLog.setAction(auditLog.action());
            sysLog.setActionLabel(auditLog.actionLabel());
            sysLog.setTargetType(auditLog.targetType());
            sysLog.setIp(getClientIp());
            sysLog.setCreatedAt(LocalDateTime.now());

            EvaluationContext ctx = buildContext(joinPoint, result);
            sysLog.setTargetId(resolve(ctx, auditLog.targetId(), 64));
            sysLog.setDetail(SensitiveTextMasker.mask(resolve(ctx, auditLog.detail(), 500)));

            logMapper.insert(sysLog);
        } catch (Exception e) {
            log.error("写入审计日志失败", e);
        }

        return result;
    }

    /**
     * 把方法参数（#参数名）和返回值（#result）绑定到 SpEL 上下文。
     */
    private EvaluationContext buildContext(ProceedingJoinPoint joinPoint, Object result) {
        StandardEvaluationContext ctx = new StandardEvaluationContext();
        String[] paramNames = ((MethodSignature) joinPoint.getSignature()).getParameterNames();
        Object[] args = joinPoint.getArgs();
        if (paramNames != null) {
            for (int i = 0; i < paramNames.length && i < args.length; i++) {
                ctx.setVariable(paramNames[i], args[i]);
            }
        }
        ctx.setVariable("result", result);
        return ctx;
    }

    /**
     * 解析 SpEL：空表达式返回 null；解析失败降级为 null（不影响业务）；
     * 结果按列宽截断，避免超出 VARCHAR 长度导致整条日志丢失。
     */
    private String resolve(EvaluationContext ctx, String expression, int maxLength) {
        if (expression == null || expression.isEmpty()) {
            return null;
        }
        try {
            Object value = parser.parseExpression(expression).getValue(ctx);
            if (value == null) {
                return null;
            }
            String text = value.toString();
            return text.length() > maxLength ? text.substring(0, maxLength) : text;
        } catch (Exception e) {
            log.warn("解析审计 SpEL 表达式失败: {} - {}", expression, e.getMessage());
            return null;
        }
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
