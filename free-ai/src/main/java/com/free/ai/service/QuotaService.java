package com.free.ai.service;

import com.free.ai.config.AiProperties;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * 日配额 + 单用户单流锁。
 * <p>
 * acquire 用一段 Lua 原子完成「查锁 → 查配额 → SET NX 锁 → INCR 请求数」，
 * 避免并发请求同时通过检查。token 数在流结束时再累加。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaService {

    private static final DefaultRedisScript<Long> ACQUIRE_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('exists', KEYS[1]) == 1 then return -2 end
            local req = tonumber(redis.call('get', KEYS[2]) or '0')
            local tok = tonumber(redis.call('get', KEYS[3]) or '0')
            if req >= tonumber(ARGV[2]) then return -1 end
            if tok >= tonumber(ARGV[3]) then return -1 end
            local ok = redis.call('set', KEYS[1], ARGV[1], 'px', ARGV[4], 'nx')
            if not ok then return -2 end
            redis.call('incr', KEYS[2])
            redis.call('expire', KEYS[2], ARGV[5])
            redis.call('expire', KEYS[3], ARGV[5])
            return 1
            """, Long.class);

    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end
            """, Long.class);

    private final StringRedisTemplate redis;
    private final AiProperties properties;

    public QuotaTicket acquire(Long userId) {
        String day = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String lockKey = "ai:lock:stream:" + userId;
        String requestKey = "ai:quota:req:" + userId + ":" + day;
        String tokenKey = "ai:quota:tok:" + userId + ":" + day;
        String token = UUID.randomUUID().toString();

        long lockTtlMs = Math.max(1000L, properties.getLimits().getStreamLockTtl().toMillis());
        long counterTtlSeconds = secondsUntilExpiry();

        try {
            Long result = redis.execute(ACQUIRE_SCRIPT, List.of(lockKey, requestKey, tokenKey),
                    token,
                    String.valueOf(properties.getLimits().getDailyRequests()),
                    String.valueOf(properties.getLimits().getDailyTokens()),
                    String.valueOf(lockTtlMs),
                    String.valueOf(counterTtlSeconds));
            if (result == null) {
                throw new IllegalStateException("Redis 配额脚本返回 null");
            }
            if (result == -2L) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR, "上一条 AI 请求仍在生成，请稍后再试");
            }
            if (result == -1L) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR, "今日 AI 额度已用完，请明天再试或联系管理员");
            }
            return new QuotaTicket(userId, lockKey, token, tokenKey, true);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            if (!properties.getLimits().isFailOpen()) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR, "AI 配额服务暂不可用，请稍后重试");
            }
            log.warn("Redis 配额检查失败，按 fail-open 放行: {}", e.getMessage());
            return new QuotaTicket(userId, lockKey, token, tokenKey, false);
        }
    }

    public void addTokens(QuotaTicket ticket, int tokens) {
        if (ticket == null || ticket.getTokenKey() == null || tokens <= 0) {
            return;
        }
        try {
            Long value = redis.opsForValue().increment(ticket.getTokenKey(), tokens);
            if (value != null) {
                redis.expire(ticket.getTokenKey(), Duration.ofSeconds(secondsUntilExpiry()));
            }
        } catch (Exception e) {
            log.warn("累加 AI token 用量失败: {}", e.getMessage());
        }
    }

    public void release(QuotaTicket ticket) {
        if (ticket == null || !ticket.isLockHeld() || ticket.getToken() == null) {
            return;
        }
        try {
            redis.execute(RELEASE_SCRIPT, List.of(ticket.getLockKey()), ticket.getToken());
        } catch (Exception e) {
            log.warn("释放 AI 流锁失败（将等待 TTL 自动过期）: {}", e.getMessage());
        }
    }

    private long secondsUntilExpiry() {
        LocalDateTime expireAt = LocalDate.now().plusDays(1).atStartOfDay().plusHours(2);
        long seconds = Duration.between(LocalDateTime.now(), expireAt).getSeconds();
        return Math.max(60L, seconds);
    }

    @Getter
    @AllArgsConstructor
    public static class QuotaTicket {
        private final Long userId;
        private final String lockKey;
        private final String token;
        private final String tokenKey;
        private final boolean lockHeld;
    }
}
