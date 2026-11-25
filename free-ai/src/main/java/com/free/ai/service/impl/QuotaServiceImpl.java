package com.free.ai.service.impl;
import com.free.ai.service.QuotaService;

import com.free.ai.config.AiProperties;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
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
 * 日配额 + 单用户并发流上限。
 * <p>
 * 每个流在 {@code ai:lock:stream:{userId}} 这个 ZSET 里占一个 member（值为本次流的随机 token，
 * score 为该流自己的过期时间戳）。acquire 用一段 Lua 原子完成「清理过期流 → 查并发数 → 查配额
 * → 占位 → INCR 请求数」，避免并发请求同时通过检查；token 数在流结束时再累加。
 * <p>
 * 单用户并发数由 {@code ai.limits.max-streams-per-user} 控制（默认 3）。超限直接拒绝、不排队：
 * 生成流可能持续数分钟，排队只会让用户干等，前端更适合立刻给出「任务已满」的提示。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaServiceImpl implements QuotaService {

    /** KEYS: 1=并发流 ZSET 2=日请求计数 3=日 token 计数 */
    private static final DefaultRedisScript<Long> ACQUIRE_SCRIPT = new DefaultRedisScript<>("""
            local kind = redis.call('type', KEYS[1])
            local name = type(kind) == 'table' and kind['ok'] or tostring(kind)
            if name ~= 'zset' and name ~= 'none' then
              -- 旧版本这里存的是 String 锁，滚动升级时直接清掉，避免 WRONGTYPE
              redis.call('del', KEYS[1])
            end
            redis.call('zremrangebyscore', KEYS[1], '-inf', ARGV[7])
            local inflight = redis.call('zcard', KEYS[1])
            local req = tonumber(redis.call('get', KEYS[2]) or '0')
            local tok = tonumber(redis.call('get', KEYS[3]) or '0')
            if req >= tonumber(ARGV[2]) then return -1 end
            if tok >= tonumber(ARGV[3]) then return -1 end
            if inflight >= tonumber(ARGV[6]) then return -2 end
            redis.call('zadd', KEYS[1], tonumber(ARGV[7]) + tonumber(ARGV[4]), ARGV[1])
            redis.call('pexpire', KEYS[1], ARGV[4])
            redis.call('incr', KEYS[2])
            redis.call('expire', KEYS[2], ARGV[5])
            redis.call('expire', KEYS[3], ARGV[5])
            return 1
            """, Long.class);

    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>("""
            return redis.call('zrem', KEYS[1], ARGV[1])
            """, Long.class);

    /** 只续期自己占的那个 member：已被清理或 token 不符时不动，避免误伤别的流 */
    private static final DefaultRedisScript<Long> RENEW_SCRIPT = new DefaultRedisScript<>("""
            if not redis.call('zscore', KEYS[1], ARGV[1]) then return 0 end
            redis.call('zadd', KEYS[1], tonumber(ARGV[2]) + tonumber(ARGV[3]), ARGV[1])
            redis.call('pexpire', KEYS[1], ARGV[3])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final AiProperties properties;

    public QuotaTicket acquire(Long userId) {
        String day = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String lockKey = "ai:lock:stream:" + userId;
        String requestKey = "ai:quota:req:" + userId + ":" + day;
        String tokenKey = "ai:quota:tok:" + userId + ":" + day;
        String token = UUID.randomUUID().toString();

        long lockTtlMs = lockTtlMillis();
        long counterTtlSeconds = secondsUntilExpiry();
        int maxStreams = maxStreamsPerUser();

        try {
            Long result = redis.execute(ACQUIRE_SCRIPT, List.of(lockKey, requestKey, tokenKey),
                    token,
                    String.valueOf(properties.getLimits().getDailyRequests()),
                    String.valueOf(properties.getLimits().getDailyTokens()),
                    String.valueOf(lockTtlMs),
                    String.valueOf(counterTtlSeconds),
                    String.valueOf(maxStreams),
                    String.valueOf(System.currentTimeMillis()));
            if (result == null) {
                throw new IllegalStateException("Redis 配额脚本返回 null");
            }
            if (result == -2L) {
                log.warn("AI 并发流已达上限 userId={}, inflight={}, limit={}（若上一请求已结束，属异常残留，等待 TTL 自动释放）",
                        userId, inflight(lockKey), maxStreams);
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "同时进行的 AI 生成已达上限（" + maxStreams + " 个），请等待其中一个完成后再试");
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

    /**
     * 续期自己占的并发位。心跳线程周期性调用：TTL 只需覆盖「两次心跳之间」，
     * 进程挂掉 / 线程卡死后该位会在 TTL 内被下一次 acquire 清理，不必等完整 TTL。
     */
    public void renew(QuotaTicket ticket) {
        if (ticket == null || !ticket.isLockHeld() || ticket.getToken() == null) {
            return;
        }
        try {
            long lockTtlMs = lockTtlMillis();
            redis.execute(RENEW_SCRIPT, List.of(ticket.getLockKey()), ticket.getToken(),
                    String.valueOf(System.currentTimeMillis()),
                    String.valueOf(lockTtlMs));
        } catch (Exception e) {
            log.warn("续期 AI 并发位失败（等待 TTL 自动过期）: {}", e.getMessage());
        }
    }

    public void release(QuotaTicket ticket) {
        if (ticket == null || !ticket.isLockHeld() || ticket.getToken() == null) {
            return;
        }
        try {
            redis.execute(RELEASE_SCRIPT, List.of(ticket.getLockKey()), ticket.getToken());
        } catch (Exception e) {
            log.warn("释放 AI 并发位失败（将等待 TTL 自动过期）: {}", e.getMessage());
        }
    }

    private long lockTtlMillis() {
        return Math.max(1000L, properties.getLimits().getStreamLockTtl().toMillis());
    }

    private int maxStreamsPerUser() {
        // 配置成 0 / 负数没有意义，兜底为 1，避免把用户彻底锁死
        return Math.max(1, properties.getLimits().getMaxStreamsPerUser());
    }

    private long inflight(String lockKey) {
        try {
            Long size = redis.opsForZSet().zCard(lockKey);
            return size == null ? -1L : size;
        } catch (Exception e) {
            return -1L;
        }
    }

    private long secondsUntilExpiry() {
        LocalDateTime expireAt = LocalDate.now().plusDays(1).atStartOfDay().plusHours(2);
        long seconds = Duration.between(LocalDateTime.now(), expireAt).getSeconds();
        return Math.max(60L, seconds);
    }

}
