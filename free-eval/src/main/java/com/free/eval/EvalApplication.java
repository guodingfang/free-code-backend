package com.free.eval;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.TimeZone;

/**
 * 生成质量评测服务。
 * <p>
 * 为什么独立成一个服务（而不是留在 free-ai 里）：
 * 一次全量评测要生成 11 次、约 20 万 token、十几分钟；它还会启动无头 Chrome 做渲染。
 * 这些跟"用户点一下生成"抢同一份线程池与内存，属于典型的批处理挤占在线请求。
 * 拆出来之后，评测可以单独部署到一台有 Chrome 的机器，也可以单独扩容，互不影响。
 * <p>
 * {@code @EnableScheduling}：定时巡检（每日汇总 / 可选定时全量评测）靠它，
 * 取代原来「Windows 计划任务每分钟调一次 PowerShell」那套。
 */
@SpringBootApplication
@EnableDiscoveryClient
@EnableScheduling
@ComponentScan(basePackages = {"com.free.eval", "com.free.common"})
@ConfigurationPropertiesScan("com.free.eval.config")
public class EvalApplication {

    public static void main(String[] args) {
        // 统一北京时间：容器默认 UTC 会让 LocalDateTime.now() 与接口返回时间偏移 8 小时
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        SpringApplication.run(EvalApplication.class, args);
    }
}
