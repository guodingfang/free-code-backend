package com.free.common.security;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * 权限校验切面
 * 从 Redis 缓存读取用户权限码进行校验
 * 缓存 key: sys:perm:{userId}, value: 逗号分隔的权限码
 */
@Slf4j
@Aspect
@Component
public class RequirePermAspect {

    private final StringRedisTemplate redisTemplate;

    private static final String PERM_CACHE_PREFIX = "sys:perm:";

    public RequirePermAspect(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Around("@annotation(requirePerm)")
    public Object around(ProceedingJoinPoint joinPoint, RequirePerm requirePerm) throws Throwable {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "未认证");
        }

        String requiredPerm = requirePerm.value();
        String cacheKey = PERM_CACHE_PREFIX + userId;

        // 从 Redis 读取权限码
        String cached = redisTemplate.opsForValue().get(cacheKey);
        if (cached == null) {
            log.warn("用户 {} 权限缓存未命中", userId);
            throw new BusinessException(ResultCode.FORBIDDEN, "无权限");
        }

        List<String> permissions = Arrays.asList(cached.split(","));

        // "*" 表示全量权限（admin）
        if (permissions.contains("*")) {
            return joinPoint.proceed();
        }

        // 校验权限码
        if (!permissions.contains(requiredPerm)) {
            log.warn("用户 {} 缺少权限: {}, 拥有: {}", userId, requiredPerm, permissions);
            throw new BusinessException(ResultCode.FORBIDDEN, "无权限");
        }

        return joinPoint.proceed();
    }
}
