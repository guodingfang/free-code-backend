package com.free.common.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

/**
 * Jackson 配置
 * <p>
 * 只对包装类型 {@code Long} 做字符串化，用于防止雪花 id 超过 JS 安全整数范围（2^53-1）后精度丢失。
 * <p>
 * <b>不要注册 {@code Long.TYPE}</b>：那会连原始 {@code long} 一起字符串化，把
 * {@code PageResult.total}、{@code LoginVO.expiresIn}、{@code HealthController.timestamp}
 * 这类本该是数值的字段变成 JSON 字符串，前端算术运算（{@code total / pageSize}）会得到错误结果。
 */
@Configuration
public class JacksonConfig {

    @Bean
    public ObjectMapper jacksonObjectMapper(Jackson2ObjectMapperBuilder builder) {
        ObjectMapper objectMapper = builder.createXmlMapper(false).build();
        SimpleModule module = new SimpleModule();
        module.addSerializer(Long.class, ToStringSerializer.instance);
        objectMapper.registerModule(module);
        return objectMapper;
    }
}
