package com.free.knowledge.config;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * 服务间只读调用配置。
 * <p>
 * free-knowledge 需要从 free-page 读取页面 / 数据源 / 字典 / 变量元数据。
 * 超时刻意设得很短：知识入库与检索不能因为 free-page 抖动而阻塞，
 * 取不到时由调用方降级（FieldMappingValidator 跳过动态校验等）。
 */
@Configuration
public class RestTemplateConfig {

    @Bean
    @LoadBalanced
    public RestTemplate loadBalancedRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(500);
        factory.setReadTimeout(1500);
        return new RestTemplate(factory);
    }
}
