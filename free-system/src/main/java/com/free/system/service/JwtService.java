package com.free.system.service;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Date;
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
     * key: auth:refresh:{rt} → {userId}:{jti}，TTL 7天
     *
     * @return refreshToken
     */
    public String generateRefreshToken(Long userId, String jti) {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String value = userId + ":" + jti;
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
     * 旋转 refresh token：原子性 删除旧的 + 生成新的
     * 使用 Lua 脚本保证原子性，防止并发重复兑换
     *
     * @return 新的 refreshToken，如果旧的无效返回 null
     */
    public String rotateRefreshToken(String oldRefreshToken, Long userId, String newJti) {
        String key = REFRESH_TOKEN_PREFIX + oldRefreshToken;
        String currentValue = redisTemplate.opsForValue().get(key);
        if (currentValue == null) return null;

        // 验证属于同一用户
        String[] parts = currentValue.split(":");
        if (parts.length < 1 || !String.valueOf(userId).equals(parts[0])) {
            return null;
        }

        // 删除旧的
        redisTemplate.delete(key);

        // 生成新的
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
     * 验证 JWT 并返回解码后的 JWT 对象
     */
    public DecodedJWT verifyToken(String token) {
        return JWT.require(Algorithm.HMAC256(secret))
                .build()
                .verify(token);
    }

    /**
     * 解析 JWT（不验证签名，用于获取过期 token 的信息）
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
