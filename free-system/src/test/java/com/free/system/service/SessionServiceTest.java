package com.free.system.service;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SessionServiceTest {

    private static final String KEY = "auth:session:epoch:7";

    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> valueOps = mock(ValueOperations.class);
    private final SessionService sessionService = new SessionService(redisTemplate);

    SessionServiceTest() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
    }

    @Test
    void nothingRevokedWithoutEpoch() {
        when(valueOps.get(KEY)).thenReturn(null);

        assertThat(sessionService.isRevoked(7L, 100L)).isFalse();
        assertThat(sessionService.epochMillis(7L)).isNull();
    }

    @Test
    void tokenIssuedAtOrBeforeEpochIsRevoked() {
        when(valueOps.get(KEY)).thenReturn("1000");

        assertThat(sessionService.isRevoked(7L, 1000L)).isTrue();
        assertThat(sessionService.isRevoked(7L, 999L)).isTrue();
    }

    @Test
    void tokenIssuedAfterEpochStaysValid() {
        when(valueOps.get(KEY)).thenReturn("1000");

        assertThat(sessionService.isRevoked(7L, 1001L)).isFalse();
    }

    @Test
    void legacyTokenWithoutIssuedAtIsTreatedAsRevokedWhenEpochExists() {
        when(valueOps.get(KEY)).thenReturn("1000");

        assertThat(sessionService.isRevoked(7L, null)).isTrue();
    }

    @Test
    void dirtyEpochValueFailsClosed() {
        when(valueOps.get(KEY)).thenReturn("not-a-number");

        assertThat(sessionService.isRevoked(7L, Long.MAX_VALUE - 1)).isTrue();
    }
}
