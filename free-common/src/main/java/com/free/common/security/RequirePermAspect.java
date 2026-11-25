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
 * <p>
 * 两种拒绝必须分开，前端处理完全不同：
 * <ul>
 *   <li>{@link ResultCode#FORBIDDEN}（1003）：缓存未命中 —— 这是**会话问题**，
 *       权限快照 2h 会过期、只在登录 / {@code GET /auth/user} 时刷新，重新登录即可自愈；</li>
 *   <li>{@link ResultCode#NO_PERMISSION}（1004）：缓存里有快照、就是没有这个码 —— 这是**授权问题**，
 *       重登一百次也没用，要管理员去配角色。</li>
 * </ul>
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
            // 缓存过期但会话还在：让前端刷新权限快照（重新登录），而不是判定「没权限」
            log.warn("用户 {} 权限缓存未命中（需重新登录刷新权限快照）", userId);
            throw new BusinessException(ResultCode.FORBIDDEN, "权限未同步，请重新登录");
        }

        List<String> permissions = Arrays.asList(cached.split(","));

        // "*" 表示全量权限（admin）
        if (permissions.contains("*")) {
            return joinPoint.proceed();
        }

        // 校验权限码：快照有效但没有这个码 = 真的没被授权
        if (!permissions.contains(requiredPerm)) {
            log.warn("用户 {} 缺少权限: {}, 拥有: {}", userId, requiredPerm, permissions);
            throw new BusinessException(ResultCode.NO_PERMISSION, "缺少功能权限: " + requiredPerm);
        }

        return joinPoint.proceed();
    }
}
