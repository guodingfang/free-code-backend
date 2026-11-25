package com.free.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

/**
 * 网关路由配置
 * 对齐设计文档 4.1 路由表（有序，精确路径优先）
 */
@Configuration
public class RouteConfig {

    @Value("${agent.uri:http://127.0.0.1:8085}")
    private String agentUri;

    // Agent 一次 run 可能包含 plan + confirm + generate 三个串行步骤，实测可达 300s。
    @Value("${agent.response-timeout-ms:600000}")
    private long agentResponseTimeoutMs;

    // 知识库的语雀 / Confluence 同步是同步接口：实测 limit=200 单批约 143–185s，
    // 整库 374 篇分两批约 3–6 分钟。这里与 agent 同宽显式放宽。
    // 不配时 Spring Cloud Gateway 默认不限响应时长，但一旦有人加了全局
    // spring.cloud.gateway.httpclient.response-timeout，这类长请求会被静默截断。
    @Value("${knowledge.response-timeout-ms:600000}")
    private long knowledgeResponseTimeoutMs;

    @Bean
    public RouteLocator customRoutes(RouteLocatorBuilder builder) {
        return builder.routes()
                // ===== free-system 路由 =====

                // 1. /api/auth/** → free-system
                .route("auth", r -> r
                        .path("/api/auth/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-system"))

                // 2. /api/users/** → free-system
                .route("users", r -> r
                        .path("/api/users/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-system"))

                // 3. /api/roles/** → free-system
                .route("roles", r -> r
                        .path("/api/roles/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-system"))

                // 4. /api/menus/** → free-system
                .route("menus", r -> r
                        .path("/api/menus/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-system"))

                // 5. /api/logs → free-system
                .route("logs", r -> r
                        .path("/api/logs", "/api/logs/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-system"))

                // 6. /api/system → free-system
                .route("system", r -> r
                        .path("/api/system", "/api/system/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-system"))

                // 7. /api/dashboard/** → free-system
                .route("dashboard", r -> r
                        .path("/api/dashboard/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-system"))

                // ===== free-page 路由 =====

                // 8. /api/pages/** → free-page
                .route("pages", r -> r
                        .path("/api/pages/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-page"))

                // 9. /api/templates/** → free-page
                .route("templates", r -> r
                        .path("/api/templates/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-page"))

                // 10. /api/modules/** → free-page
                .route("modules", r -> r
                        .path("/api/modules/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-page"))

                // 11. /api/dataSources/** → free-page
                .route("dataSources", r -> r
                        .path("/api/dataSources/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-page"))

                // 12. /api/variables/** → free-page
                .route("variables", r -> r
                        .path("/api/variables/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-page"))

                // 13. /api/components/** → free-page
                .route("components", r -> r
                        .path("/api/components/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-page"))

                // 14. /api/dicts/** → free-page
                .route("dicts", r -> r
                        .path("/api/dicts/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-page"))

                // 15. /api/styleSets/** → free-page
                .route("styleSets", r -> r
                        .path("/api/styleSets/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-page"))

                // 16. /api/demo → free-page（白名单，免鉴权）
                .route("demo", r -> r
                        .path("/api/demo", "/api/demo/**")
                        .filters(f -> f.stripPrefix(0))
                        .uri("lb://free-page"))

                // ===== free-knowledge 路由 =====

                // 17. /api/knowledge/** → free-knowledge（必须过 JWT，不加入白名单）
                //     含 /documents/yuque|confluence/sync 这类长同步（实测 3–6 分钟），
                //     路由级超时显式放宽到 knowledgeResponseTimeoutMs。
                .route("knowledge", r -> r
                        .path("/api/knowledge/**")
                        .filters(f -> f.stripPrefix(0))
                        .metadata(Map.of("response-timeout", knowledgeResponseTimeoutMs))
                        .uri("lb://free-knowledge"))

                // ===== free-ai 路由 =====

                // 18. /api/ai/** → free-ai（必须过 JWT，不加入白名单）
                //     SSE 单条连接可能持续几分钟，路由级超时只放宽 AI，不影响其它服务。
                .route("ai", r -> r
                        .path("/api/ai/**")
                        .filters(f -> f.stripPrefix(0))
                        .metadata(Map.of("response-timeout", 240_000))
                        .uri("lb://free-ai"))

                // 19. /api/agent/** → free-agent（Python，独立部署；不加入白名单）
                //     一次 run 可能串行执行 plan → confirm → generate，实测整链 240–300s，
                //     与 free-ai 同宽的超时会把正常的长任务截断成空响应（客户端只看到连接断开）。
                //     这里单独放宽到 agentResponseTimeoutMs，需要更长时改配置即可。
                .route("agent", r -> r
                        .path("/api/agent/**")
                        .filters(f -> f.stripPrefix(0))
                        .metadata(Map.of("response-timeout", agentResponseTimeoutMs))
                        .uri(agentUri))

                .build();
    }
}
