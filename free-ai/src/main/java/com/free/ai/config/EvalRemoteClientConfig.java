package com.free.ai.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * free-ai → free-eval 的只读调用配置（质量总览用）。
 * <p>
 * 超时刻意给小：总览是首屏聚合视图，评测服务慢的时候宁可那一格显示「取不到」，
 * 也不要让整个页面等 2 秒。这几个端点本身都是索引查询，正常在几十毫秒内。
 * <p>
 * 该 RestTemplate **不带任何评测写权限的凭据**：只调 GET 只读端点，
 * 不需要 JWT（评测服务的只读端点没有 @RequirePerm）。
 */
@Configuration
public class EvalRemoteClientConfig {

    @Bean
    @LoadBalanced
    public RestTemplate evalRemoteRestTemplate(
            @Value("${ai.eval.remote-connect-timeout:500ms}") java.time.Duration connectTimeout,
            @Value("${ai.eval.remote-read-timeout:1500ms}") java.time.Duration readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Math.max(connectTimeout.toMillis(), 1L));
        factory.setReadTimeout((int) Math.max(readTimeout.toMillis(), 1L));
        return new RestTemplate(factory);
    }
}
