package com.free.gateway.filter;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * JWT 工具类（网关侧：只做验签与解析，不签发）
 * 使用 auth0 java-jwt
 * <p>
 * 不配置有效期：{@code verifier.verify()} 默认就会校验 {@code exp} / {@code nbf}，
 * 过期 token 直接抛 {@link JWTVerificationException}。签发与有效期归 free-system 的
 * {@code JwtService}（{@code jwt.expire-seconds}）管。
 */
@Slf4j
@Component
public class JwtUtil {

    /**
     * 必须与 free-system 的 {@code jwt.secret} 完全一致（本服务验签、free-system 签发）。
     * 两边各自从 Nacos 的 free-gateway.yml / free-system.yml 读取，
     * 只改一边会导致所有请求统一返回 1002，且日志里只有 "Signature resulted invalid"。
     */
    @Value("${jwt.secret:free-code-default-secret-key-2024}")
    private String secret;

    /**
     * 解析并校验 JWT
     *
     * @return DecodedJWT 校验通过返回解码后的 JWT
     * @throws JWTVerificationException 校验失败（签名不符 / 已过期 / 尚未生效）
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
}
