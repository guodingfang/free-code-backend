package com.free.system.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 用户级会话失效标记（session epoch）。
 * <p>
 * {@code auth:session:epoch:{userId}} 存的是最近一次「作废全部会话」的时间戳（毫秒）。
 * 登出、改密、重置密码、停用、删除、改角色时提升；
 * 判定规则是 **refresh token 的签发时间早于该时间戳即失效** —— 因此登录不需要清除标记，
 * 新签发的 refresh token 天然晚于 epoch，旧 token 则永久失效。
 * <p>
 * 注意：网关只校验 access token 的 jti 黑名单，不校验 epoch，
 * 因此已签发的 access token 仍可能在剩余有效期内（默认 15 分钟）继续使用。
 */
@Service
@RequiredArgsConstructor
public class SessionService {

    private static final String EPOCH_PREFIX = "auth:session:epoch:";
    private static final Duration EPOCH_TTL = Duration.ofDays(7);

    private final StringRedisTemplate redisTemplate;

    /**
     * 使该用户此刻之前签发的所有 refresh token 失效。
     */
    public void revokeAll(Long userId) {
        if (userId == null) {
            return;
        }
        redisTemplate.opsForValue().set(
                EPOCH_PREFIX + userId,
                String.valueOf(System.currentTimeMillis()),
                EPOCH_TTL.toSeconds(), TimeUnit.SECONDS);
    }

    /**
     * 最近一次全量作废的时间戳（毫秒）；从未作废过返回 {@code null}。
     */
    public Long epochMillis(Long userId) {
        if (userId == null) {
            return null;
        }
        String value = redisTemplate.opsForValue().get(EPOCH_PREFIX + userId);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            // 脏数据按「已作废」处理：宁可让用户重新登录，也不能放过旧 token
            return Long.MAX_VALUE;
        }
    }

    /**
     * 签发于 {@code issuedAtMillis} 的 refresh token 是否已被作废。
     */
    public boolean isRevoked(Long userId, Long issuedAtMillis) {
        Long epoch = epochMillis(userId);
        if (epoch == null) {
            return false;
        }
        // 缺少签发时间的旧格式 token 无法证明自己是「新」的，按已作废处理
        return issuedAtMillis == null || issuedAtMillis <= epoch;
    }
}
