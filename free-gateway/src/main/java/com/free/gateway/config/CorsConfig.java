package com.free.gateway.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

/**
 * CORS 跨域配置
 * <p>
 * 来源由配置项 {@code cors.allowed-origins}（逗号分隔）控制，两种模式：
 * <ul>
 *   <li>{@code *} —— 放行任意来源。<b>开发阶段使用</b>：Vite dev proxy 会透传前端的
 *       {@code Origin} 头（{@code changeOrigin} 只改 Host，不动 Origin），
 *       而浏览器对同源 POST 也一定带 Origin，白名单模式下这些请求会被一律 403。
 *       注意 {@code addAllowedOriginPattern("*")} 会反射请求 Origin 并回以
 *       {@code Access-Control-Allow-Credentials: true}；当前鉴权走
 *       {@code Authorization}（Bearer），浏览器不会自动携带，风险可控。</li>
 *   <li>显式域名列表 —— 生产必须用这个，例：{@code https://admin.example.com}。
 *       收紧只需改配置 {@code CORS_ALLOWED_ORIGINS}，不用改代码。</li>
 * </ul>
 * <p>
 * 补充：CORS 拒绝的返回是 <b>403 + 空 body + 无日志</b>（Spring 反应式版
 * {@code DefaultCorsProcessor.rejectRequest()} 只 setComplete），排障时容易误判成业务 403。
 */
@Slf4j
@Configuration
public class CorsConfig {

    @Value("${cors.allowed-origins}")
    private String allowedOrigins;

    @Bean
    public CorsWebFilter corsWebFilter() {
        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        if (origins.isEmpty()) {
            throw new IllegalStateException("cors.allowed-origins 不能为空");
        }

        CorsConfiguration config = new CorsConfiguration();
        if (origins.contains("*")) {
            log.warn("CORS 放行所有来源（开发模式），上生产前必须把 cors.allowed-origins 改为显式域名列表");
            config.addAllowedOriginPattern("*");
        } else {
            log.info("CORS 允许来源: {}", origins);
            config.setAllowedOrigins(origins);
        }
        config.addAllowedMethod("*");
        config.addAllowedHeader("*");
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return new CorsWebFilter(source);
    }
}
