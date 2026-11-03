package com.free.common.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.TimeZone;

/**
 * Jackson 配置
 * <p>
 * 只对包装类型 {@code Long} 做字符串化，用于防止雪花 id 超过 JS 安全整数范围（2^53-1）后精度丢失。
 * <p>
 * <b>不要注册 {@code Long.TYPE}</b>：那会连原始 {@code long} 一起字符串化，把
 * {@code PageResult.total}、{@code LoginVO.expiresIn}、{@code HealthController.timestamp}
 * 这类本该是数值的字段变成 JSON 字符串，前端算术运算（{@code total / pageSize}）会得到错误结果。
 * <p>
 * 时间统一按北京时间序列化为 {@code yyyy-MM-dd HH:mm:ss}（24 小时制），
 * 不再是 ISO 的 {@code 2026-11-03T12:00:00}。JVM 默认时区由各服务启动类设为 Asia/Shanghai。
 */
@Configuration
public class JacksonConfig {

    private static final DateTimeFormatter DATE_TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Bean
    public ObjectMapper jacksonObjectMapper(Jackson2ObjectMapperBuilder builder) {
        ObjectMapper objectMapper = builder
                .timeZone(TimeZone.getTimeZone("Asia/Shanghai"))
                .createXmlMapper(false)
                .build();
        SimpleModule module = new SimpleModule();
        module.addSerializer(Long.class, ToStringSerializer.instance);
        // 后注册的模块会覆盖 JavaTimeModule 的默认 ISO 序列化
        module.addSerializer(LocalDateTime.class, new LocalDateTimeSerializer(DATE_TIME_FORMATTER));
        objectMapper.registerModule(module);
        return objectMapper;
    }
}
