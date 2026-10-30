package com.free.page.config;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * 服务间只读调用配置。
 * <p>
 * 聚合接口中的系统设置来自 free-system，通过 Nacos 服务发现 + LoadBalancer 访问；
 * 超时刻意设得很短：设置是非关键数据，取不到时 bootstrap 返回 settings=null，不能阻塞编辑器首屏。
 */
@Configuration
public class RestTemplateConfig {

    @Bean
    @LoadBalanced
    public RestTemplate loadBalancedRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(500);
        factory.setReadTimeout(1000);
        return new RestTemplate(factory);
    }
}
