package com.free.system.util;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.UUID;

/**
 * JWT 工具类（系统服务端，用于签发 token）
 */
@Component
public class JwtUtil {

    @Value("${jwt.secret:free-code-default-secret-key-2024}")
    private String secret;

    @Value("${jwt.expiration:7200}")
    private long expirationSeconds;

    /**
     * 签发 JWT
     *
     * @param userId   用户 ID
     * @param username 用户名
     * @return JWT token
     */
    public String generateToken(Long userId, String username) {
        Date now = new Date();
        Date expiresAt = new Date(now.getTime() + expirationSeconds * 1000);

        return JWT.create()
                .withSubject(String.valueOf(userId))
                .withClaim("username", username)
                .withJWTId(UUID.randomUUID().toString())
                .withIssuedAt(now)
                .withExpiresAt(expiresAt)
                .sign(Algorithm.HMAC256(secret));
    }

    /**
     * 获取过期时间（秒）
     */
    public long getExpirationSeconds() {
        return expirationSeconds;
    }
}
