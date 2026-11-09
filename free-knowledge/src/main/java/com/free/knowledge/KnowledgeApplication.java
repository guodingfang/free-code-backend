package com.free.knowledge;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.TimeZone;

@SpringBootApplication
@EnableDiscoveryClient
@EnableScheduling
@ComponentScan(basePackages = {"com.free.knowledge", "com.free.common"})
@MapperScan("com.free.knowledge.mapper")
public class KnowledgeApplication {

    public static void main(String[] args) {
        // 统一北京时间：容器默认 UTC 会让 LocalDateTime.now() 与接口返回时间偏移 8 小时
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        SpringApplication.run(KnowledgeApplication.class, args);
    }
}
