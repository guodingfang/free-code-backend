package com.free.ai.config;

import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.ReadTimeoutHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Configuration
public class WebClientConfig {

    @Bean
    public WebClient aiWebClient(AiProperties properties) {
        AiProperties.Provider provider = properties.getProvider();
        String baseUrl = normalizeBaseUrl(provider.getBaseUrl());
        validateBaseUrl(baseUrl, provider);

        Duration connectTimeout = provider.getConnectTimeout() != null
                ? provider.getConnectTimeout() : Duration.ofSeconds(5);
        Duration responseTimeout = provider.getResponseTimeout() != null
                ? provider.getResponseTimeout() : Duration.ofSeconds(60);
        Duration idleTimeout = provider.getIdleTimeout() != null
                ? provider.getIdleTimeout() : Duration.ofSeconds(60);

        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) connectTimeout.toMillis())
                .responseTimeout(responseTimeout)
                .doOnConnected(conn -> conn.addHandlerLast(
                        new ReadTimeoutHandler(idleTimeout.toMillis(), TimeUnit.MILLISECONDS)));

        WebClient.Builder builder = WebClient.builder()
                .baseUrl(baseUrl)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(provider.getMaxInMemorySize()));

        if (StringUtils.hasText(provider.getApiKey())) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + provider.getApiKey());
        }
        return builder.build();
    }

    private String normalizeBaseUrl(String baseUrl) {
        if (!StringUtils.hasText(baseUrl)) {
            throw new IllegalStateException("ai.provider.base-url 未配置");
        }
        String value = baseUrl.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private void validateBaseUrl(String baseUrl, AiProperties.Provider provider) {
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("ai.provider.base-url 不是合法 URL", e);
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalStateException("ai.provider.base-url 只允许 http/https");
        }
        if ("http".equalsIgnoreCase(scheme) && !provider.isAllowInsecureBaseUrl()) {
            throw new IllegalStateException("ai.provider.base-url 使用了 HTTP，请配置 HTTPS 或显式打开 allow-insecure-base-url");
        }
        List<String> allowlist = provider.getHostAllowlist();
        List<String> effective = allowlist == null
                ? List.of()
                : allowlist.stream().filter(StringUtils::hasText).map(String::trim).toList();
        if (!effective.isEmpty()) {
            String host = uri.getHost();
            if (host == null || effective.stream().noneMatch(item -> item.equalsIgnoreCase(host))) {
                throw new IllegalStateException("ai.provider.base-url 的 host 不在 host-allowlist 中: " + host);
            }
        }
    }
}
