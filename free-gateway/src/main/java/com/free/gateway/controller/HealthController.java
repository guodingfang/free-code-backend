package com.free.gateway.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.Map;

/**
 * 网关健康检查。
 * <p>
 * 网关不依赖 free-common（free-common 是 Servlet 栈），因此这里单独提供 /health。
 * 该路径在 {@code AuthGlobalFilter} 白名单内，匿名可访问，只返回存活状态，不探测下游。
 */
@RestController
public class HealthController {

    @GetMapping("/health")
    public Mono<Map<String, String>> health() {
        return Mono.just(Map.of(
                "status", "UP",
                "service", "free-gateway"
        ));
    }
}
