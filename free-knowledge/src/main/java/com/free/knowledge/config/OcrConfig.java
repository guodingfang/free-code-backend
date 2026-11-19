package com.free.knowledge.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * OCR 服务的 HTTP 客户端配置。
 * <p>
 * 与 {@link EmbeddingConfig} 同理：刻意不使用 {@code @LoadBalanced} —— free-ocr 是内网独立服务，
 * 不在 Nacos 服务发现里，也不能复用带 LLM / embedding 凭据的客户端。
 * <p>
 * 两个 bean 分开建：识别可用几十秒（大页、CPU 推理），而 /health 探测必须秒级返回，
 * 否则前端的状态接口会被上游拖住。
 */
@Configuration
public class OcrConfig {

    /** 识别调用：读超时可以很长 */
    @Bean
    public RestTemplate ocrRestTemplate(KnowledgeProperties properties) {
        KnowledgeProperties.Ocr ocr = properties.getOcr();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(millis(ocr.getConnectTimeout(), 2_000));
        factory.setReadTimeout(millis(ocr.getReadTimeout(), 60_000));
        return new RestTemplate(factory);
    }

    /** 健康检查 / 版本探测：短超时，失败即降级 */
    @Bean
    public RestTemplate ocrProbeRestTemplate(KnowledgeProperties properties) {
        KnowledgeProperties.Ocr ocr = properties.getOcr();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(millis(ocr.getProbeTimeout(), 2_000));
        factory.setReadTimeout(millis(ocr.getProbeTimeout(), 2_000));
        return new RestTemplate(factory);
    }

    private int millis(java.time.Duration value, int fallback) {
        return value == null ? fallback : (int) Math.max(value.toMillis(), 1L);
    }
}
