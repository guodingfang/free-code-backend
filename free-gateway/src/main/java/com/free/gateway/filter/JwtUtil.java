package com.free.gateway.filter;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Date;

/**
 * JWT 工具类
 * 使用 auth0 java-jwt
 */
@Slf4j
@Component
public class JwtUtil {

    @Value("${jwt.secret:free-code-default-secret-key-2024}")
    private String secret;

    @Value("${jwt.expiration:7200}")
    private long expirationSeconds;

    /**
     * 解析并校验 JWT
     *
     * @return DecodedJWT 校验通过返回解码后的 JWT
     * @throws JWTVerificationException 校验失败
     */
    public DecodedJWT verify(String token) throws JWTVerificationException {
        Algorithm algorithm = Algorithm.HMAC256(secret);
        JWTVerifier verifier = JWT.require(algorithm).build();
        return verifier.verify(token);
    }

    /**
     * 获取用户 ID（subject）
     */
    public String getUserId(DecodedJWT jwt) {
        return jwt.getSubject();
    }

    /**
     * 获取用户名
     */
    public String getUsername(DecodedJWT jwt) {
        return jwt.getClaim("username").asString();
    }

    /**
     * 获取 JTI（JWT ID，用于黑名单）
     */
    public String getJti(DecodedJWT jwt) {
        return jwt.getId();
    }

    /**
     * 获取剩余有效时间（秒）
     */
    public long getRemainingSeconds(DecodedJWT jwt) {
        Date expiresAt = jwt.getExpiresAt();
        if (expiresAt == null) {
            return expirationSeconds;
        }
        return Math.max(0, (expiresAt.getTime() - System.currentTimeMillis()) / 1000);
    }
}
