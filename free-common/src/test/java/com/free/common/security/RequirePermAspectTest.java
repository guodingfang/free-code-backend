package com.free.common.security;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 1003 与 1004 的分流是前端「重登」与「找管理员」两条路径的唯一依据，
 * 两者一旦混用，用户会被引导反复重登却永远进不去。
 */
class RequirePermAspectTest {

    private static final Long USER_ID = 7L;

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private ProceedingJoinPoint joinPoint;

    @SuppressWarnings("unchecked")
    private RequirePermAspect aspectWithCached(String cachedValue) {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        joinPoint = mock(ProceedingJoinPoint.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("sys:perm:" + USER_ID)).thenReturn(cachedValue);
        return new RequirePermAspect(redisTemplate);
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void cacheMissIs1003BecauseReloginFixesIt() {
        UserContext.set(USER_ID, "tester");
        RequirePermAspect aspect = aspectWithCached(null);

        assertThatThrownBy(() -> aspect.around(joinPoint, perm("knowledge:task:view")))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode())
                        .isEqualTo(ResultCode.FORBIDDEN.getCode()));
    }

    @Test
    void missingCodeInFreshSnapshotIs1004BecauseReloginWillNotHelp() {
        UserContext.set(USER_ID, "tester");
        RequirePermAspect aspect = aspectWithCached("page:create,page:update");

        assertThatThrownBy(() -> aspect.around(joinPoint, perm("knowledge:task:manage")))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode())
                        .isEqualTo(ResultCode.NO_PERMISSION.getCode()))
                .hasMessageContaining("knowledge:task:manage");
    }

    @Test
    void wildcardAlwaysPasses() throws Throwable {
        UserContext.set(USER_ID, "admin");
        RequirePermAspect aspect = aspectWithCached("*");
        when(joinPoint.proceed()).thenReturn("ok");

        assertThat(aspect.around(joinPoint, perm("knowledge:ops:manage"))).isEqualTo("ok");
    }

    @Test
    void grantedCodePasses() throws Throwable {
        UserContext.set(USER_ID, "tester");
        RequirePermAspect aspect = aspectWithCached("knowledge:task:view,knowledge:task:manage");
        when(joinPoint.proceed()).thenReturn("ok");

        assertThat(aspect.around(joinPoint, perm("knowledge:task:manage"))).isEqualTo("ok");
    }

    @Test
    void anonymousIs1002() {
        UserContext.clear();
        RequirePermAspect aspect = aspectWithCached("*");

        assertThatThrownBy(() -> aspect.around(joinPoint, perm("knowledge:task:view")))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode())
                        .isEqualTo(ResultCode.UNAUTHORIZED.getCode()));
    }

    private RequirePerm perm(String value) {
        RequirePerm annotation = mock(RequirePerm.class);
        when(annotation.value()).thenReturn(value);
        return annotation;
    }
}
