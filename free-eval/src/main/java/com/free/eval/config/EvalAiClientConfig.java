package com.free.eval.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;

/**
 * 调 free-ai 生成接口用的 WebClient。
 * <p>
 * 必须 {@code @LoadBalanced}：baseUrl 写成 {@code http://free-ai}（服务名），
 * 由 Nacos + Spring Cloud LoadBalancer 解析成实际实例。
 * 不加上这个注解时，“free-ai” 会被当成真实域名去 DNS 查，启动不报错、调用时 500。
 * <p>
 * 响应超时单独放宽：生成是长请求（page_modify 实测单条 182s），
 * 用默认超时会把正常长任务截断成"空响应"，再被误判成生成失败 —— 那是测量错误。
 */
@Configuration
public class EvalAiClientConfig {

    /**
     * 必须 {@code @LoadBalanced}：baseUrl 用服务名 {@code http://free-ai}，
     * 由 Nacos + LoadBalancer 解析成实际实例。
     * <p>
     * ⚠️ 不加这个注解时，"free-ai" 会被当成真实域名去 DNS 查：启动不报错，
     * 调用时才 500（UnresolvedAddressException），排查起来很费时间。
     */
    @Bean
    @LoadBalanced
    public WebClient.Builder evalWebClientBuilder() {
        return WebClient.builder();
    }

    @Bean
    public WebClient evalAiWebClient(
            @Qualifier("evalWebClientBuilder") WebClient.Builder builder,
            @Value("${eval.ai.service-id:free-ai}") String serviceId,
            @Value("${eval.ai.generate-timeout:300s}") Duration generateTimeout,
            @Value("${eval.ai.connect-timeout:5s}") Duration connectTimeout) {
        HttpClient httpClient = HttpClient.create()
                .responseTimeout(generateTimeout)
                .option(io.netty.channel.ChannelOption.CONNECT_TIMEOUT_MILLIS,
                        (int) Math.max(connectTimeout.toMillis(), 1L));
        return builder
                .baseUrl("http://" + serviceId)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                // 评测返回的是整份 PageSchema（可能几十万字符），默认 256KB 缓冲会直接报
                // "Exceeded limit on max bytes to buffer"，看起来像生成失败
                .codecs(config -> config.defaultCodecs().maxInMemorySize(32 * 1024 * 1024))
                .build();
    }
}
