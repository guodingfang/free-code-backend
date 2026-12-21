package com.free.gateway.filter;

import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * JWT 鉴权全局过滤器
 * - 白名单路径直接放行
 * - 其它路径校验 JWT 签名 + 有效期 + Redis 黑名单
 * - 校验通过后注入 X-User-Id / X-Username 请求头
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthGlobalFilter implements GlobalFilter, Ordered {

    private final JwtUtil jwtUtil;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /** 白名单路径 */
    private static final List<String> WHITE_LIST = List.of(
            // 健康检查（容器健康探针，匿名）
            "/health",
            "/api/auth/login",
            "/api/auth/refresh",
            "/api/auth/logout",
            "/api/auth/exchange",
            "/api/demo",
            "/api/demo/**",
            // 匿名读取已发布页面：必须精确匹配，禁止写成 /api/pages/**（否则 /detail 会泄露草稿）
            "/api/pages/published",
            // 模块页面菜单：与 published 同口径（prod 匿名；dev/test/pre 由 free-page 要求登录）
            "/api/pages/published/menu",
            // 物料静态资源：页面/组件直接 <img src=...> 引用，浏览器无法带 Authorization 头。
            // 必须精确匹配；管理接口 /api/materials/list|upload|update|delete|detail 仍要求 JWT。
            "/api/materials/asset"
    );

    @Override
    public int getOrder() {
        return -100;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();

        // 白名单放行，但仍尽力解析可选登录态：
        // /api/pages/published?env=test 需要登录，匿名只能读 prod。
        // 同时必须先剥离客户端伪造的 X-User-Id 等身份头。
        if (isWhiteListed(path)) {
            return passWithOptionalIdentity(exchange, chain);
        }

        // 取 Authorization 头
        String authHeader = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return unauthorized(exchange, "缺少认证信息");
        }

        String token = authHeader.substring(7);

        // 解析 JWT
        DecodedJWT jwt;
        try {
            jwt = jwtUtil.verify(token);
        } catch (JWTVerificationException e) {
            log.warn("JWT 校验失败: {}", e.getMessage());
            return unauthorized(exchange, "token 无效或已过期");
        }

        // 检查 Redis 黑名单
        String jti = jwtUtil.getJti(jwt);
        String blacklistKey = "auth:token:blacklist:" + jti;

        return redisTemplate.hasKey(blacklistKey)
                .flatMap(isBlacklisted -> {
                    if (Boolean.TRUE.equals(isBlacklisted)) {
                        return unauthorized(exchange, "token 已失效");
                    }

                    // 注入用户信息到请求头（先剥离入站同名头，防客户端伪造）
                    String userId = jwtUtil.getUserId(jwt);
                    String username = jwtUtil.getUsername(jwt);

                    ServerHttpRequest mutatedRequest = request.mutate()
                            .headers(h -> {
                                h.remove("X-User-Id");
                                h.remove("X-Username");
                                h.remove("X-Token-Jti");
                            })
                            .header("X-User-Id", userId)
                            .header("X-Username", username)
                            .header("X-Token-Jti", jti)
                            .build();

                    return chain.filter(exchange.mutate().request(mutatedRequest).build());
                });
    }

    private boolean isWhiteListed(String path) {
        return WHITE_LIST.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    /**
     * 白名单路径的「可选鉴权」：
     * <ul>
     *   <li>始终剥离入站身份头，防止客户端伪造 X-User-Id；</li>
     *   <li>带有效 Bearer token 时注入真实身份（供测试环境页面等场景使用）；</li>
     *   <li>token 缺失、无效、已拉黑或 Redis 异常时按匿名放行，不影响公开接口可用性。</li>
     * </ul>
     */
    private Mono<Void> passWithOptionalIdentity(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest anonymousRequest = stripIdentityHeaders(exchange.getRequest());
        String authHeader = anonymousRequest.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return chain.filter(exchange.mutate().request(anonymousRequest).build());
        }

        DecodedJWT jwt;
        try {
            jwt = jwtUtil.verify(authHeader.substring(7));
        } catch (JWTVerificationException e) {
            return chain.filter(exchange.mutate().request(anonymousRequest).build());
        }

        String jti = jwtUtil.getJti(jwt);
        return redisTemplate.hasKey("auth:token:blacklist:" + jti)
                .onErrorResume(e -> {
                    // Redis 故障时按匿名放行：宁可不注入身份，也不让公开接口不可用
                    log.warn("白名单请求校验黑名单失败，按匿名放行: {}", e.getMessage());
                    return reactor.core.publisher.Mono.just(true);
                })
                .flatMap(isBlacklisted -> {
                    ServerHttpRequest request = anonymousRequest;
                    if (!Boolean.TRUE.equals(isBlacklisted)) {
                        request = anonymousRequest.mutate()
                                .header("X-User-Id", jwtUtil.getUserId(jwt))
                                .header("X-Username", jwtUtil.getUsername(jwt))
                                .header("X-Token-Jti", jti)
                                .build();
                    }
                    return chain.filter(exchange.mutate().request(request).build());
                });
    }

    private ServerHttpRequest stripIdentityHeaders(ServerHttpRequest request) {
        return request.mutate()
                .headers(h -> {
                    h.remove("X-User-Id");
                    h.remove("X-Username");
                    h.remove("X-Token-Jti");
                })
                .build();
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.OK);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        Map<String, Object> body = new HashMap<>();
        body.put("code", 1002);
        body.put("data", null);
        body.put("message", message);

        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            bytes = "{\"code\":1002,\"data\":null,\"message\":\"未认证\"}".getBytes(StandardCharsets.UTF_8);
        }

        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }
}
