package com.free.page;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.context.annotation.ComponentScan;

import java.util.TimeZone;

@SpringBootApplication
@EnableDiscoveryClient
@ComponentScan(basePackages = {"com.free.page", "com.free.common"})
@MapperScan("com.free.page.mapper")
public class PageApplication {

    public static void main(String[] args) {
        // 统一北京时间：容器默认 UTC 会让 LocalDateTime.now() 与接口返回时间偏移 8 小时
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        SpringApplication.run(PageApplication.class, args);
    }
}
