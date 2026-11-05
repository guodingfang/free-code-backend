package com.free.system.service;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * JWT 签发与验证服务
 * 使用 auth0 java-jwt，HS256 算法
 */
@Service
public class JwtService {

    @Value("${jwt.secret:free-code-default-secret-key-2024}")
    private String secret;

    /** access token 有效期（秒），默认 15min */
    @Value("${jwt.expire-seconds:900}")
    private long expireSeconds;

    /** refresh token 有效期（秒），默认 7天 */
    @Value("${jwt.refresh-expire-seconds:604800}")
    private long refreshExpireSeconds;

    private static final String REFRESH_TOKEN_PREFIX = "auth:refresh:";

    /**
     * 原子消费 refresh token：校验归属后删除，返回旧值。
     * <p>
     * 必须用 Lua 而不是 get + delete：并发刷新时只有一个请求能拿到旧值，
     * 另一个返回 nil，从而触发上层的复用检测。
     */
    private static final DefaultRedisScript<String> ROTATE_SCRIPT = new DefaultRedisScript<>("""
            local v = redis.call('get', KEYS[1])
            if not v then return nil end
            local sep = string.find(v, ':')
            if not sep then return nil end
            local uid = string.sub(v, 1, sep - 1)
            if uid ~= ARGV[1] then return nil end
            redis.call('del', KEYS[1])
            return v
            """, String.class);

    private final StringRedisTemplate redisTemplate;

    public JwtService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 签发 JWT access token
     */
    public String generateToken(Long userId, String username) {
        Date now = new Date();
        Date expireAt = new Date(now.getTime() + expireSeconds * 1000);
        String jti = UUID.randomUUID().toString();

        return JWT.create()
                .withJWTId(jti)
                .withSubject(String.valueOf(userId))
                .withClaim("username", username)
                .withIssuedAt(now)
                .withExpiresAt(expireAt)
                .sign(Algorithm.HMAC256(secret));
    }

    /**
     * 生成 refresh token（不透明随机串），存入 Redis
     * key: auth:refresh:{rt} → {userId}:{jti}:{issuedAtMillis}，TTL 7天
     * <p>
     * 末尾的签发时间用于和 {@code auth:session:epoch:{userId}} 比较：
     * 早于 epoch 的 token 在用户登出/改密后一律失效。
     *
     * @return refreshToken
     */
    public String generateRefreshToken(Long userId, String jti) {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String value = userId + ":" + jti + ":" + System.currentTimeMillis();
        redisTemplate.opsForValue().set(
                REFRESH_TOKEN_PREFIX + refreshToken, value,
                refreshExpireSeconds, TimeUnit.SECONDS
        );
        return refreshToken;
    }

    /**
     * 验证 refresh token 并返回 userId
     * 不删除（由 rotateRefreshToken 原子完成旋转）
     *
     * @return userId，如果无效返回 null
     */
    public Long validateRefreshToken(String refreshToken) {
        String value = redisTemplate.opsForValue().get(REFRESH_TOKEN_PREFIX + refreshToken);
        if (value == null) return null;
        String[] parts = value.split(":");
        if (parts.length < 1) return null;
        try {
            return Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 获取 refresh token 关联的 jti
     */
    public String getRefreshTokenJti(String refreshToken) {
        String value = redisTemplate.opsForValue().get(REFRESH_TOKEN_PREFIX + refreshToken);
        if (value == null) return null;
        String[] parts = value.split(":");
        return parts.length >= 2 ? parts[1] : null;
    }

    /**
     * 获取 refresh token 的签发时间（毫秒）。
     *
     * @return 签发时间；token 不存在或旧格式（无签发时间）时返回 {@code null}
     */
    public Long getRefreshTokenIssuedAt(String refreshToken) {
        String value = redisTemplate.opsForValue().get(REFRESH_TOKEN_PREFIX + refreshToken);
        if (value == null) return null;
        String[] parts = value.split(":");
        if (parts.length < 3) return null;
        try {
            return Long.parseLong(parts[2]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 旋转 refresh token：原子性「校验归属 + 删除旧的」，成功后再生成新的。
     * <p>
     * 并发刷新时 Lua 保证只有一个请求能消费旧 token，另一个返回 {@code null}，
     * 由调用方按「疑似复用」处理。
     *
     * @return 新的 refreshToken，如果旧的无效返回 null
     */
    public String rotateRefreshToken(String oldRefreshToken, Long userId, String newJti) {
        String consumed = redisTemplate.execute(
                ROTATE_SCRIPT,
                List.of(REFRESH_TOKEN_PREFIX + oldRefreshToken),
                String.valueOf(userId));
        if (consumed == null) {
            return null;
        }
        return generateRefreshToken(userId, newJti);
    }

    /**
     * 删除 refresh token（登出时使用）
     */
    public void deleteRefreshToken(String refreshToken) {
        if (refreshToken != null) {
            redisTemplate.delete(REFRESH_TOKEN_PREFIX + refreshToken);
        }
    }

    /**
     * 获取 access token 有效期（秒）
     */
    public long getExpireSeconds() {
        return expireSeconds;
    }

    /**
     * 验证 access token：校验签名与有效期。
     *
     * @return 解码后的 JWT；签名错误、格式错误或已过期时返回 {@code null}
     */
    public DecodedJWT verify(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            return JWT.require(Algorithm.HMAC256(secret)).build().verify(token);
        } catch (JWTVerificationException e) {
            return null;
        }
    }

    /**
     * 解析 JWT（<b>不验证签名</b>）。
     * <p>
     * 只能用于解析本服务刚刚签发的 token；任何来自请求头的 token 都必须先走
     * {@link #verify(String)}，否则可被伪造 {@code sub} 冒充任意用户。
     */
    public DecodedJWT decodeToken(String token) {
        return JWT.decode(token);
    }

    public Long getUserId(DecodedJWT jwt) {
        return Long.parseLong(jwt.getSubject());
    }

    public String getUsername(DecodedJWT jwt) {
        return jwt.getClaim("username").asString();
    }

    public String getJti(DecodedJWT jwt) {
        return jwt.getId();
    }

    public long getRemainingSeconds(DecodedJWT jwt) {
        Date expiresAt = jwt.getExpiresAt();
        if (expiresAt == null) return 0;
        long remaining = (expiresAt.getTime() - System.currentTimeMillis()) / 1000;
        return Math.max(remaining, 0);
    }
}
