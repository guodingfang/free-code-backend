package com.free.eval.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.stereotype.Component;

/**
 * 评测域用的 JSON 工具。
 * <p>
 * 与 {@code com.free.ai.support.AiJson} 的实现相同，**刻意各留一份**：
 * 两个模块之间不该为了一个 65 行的工具类产生依赖。
 * 将来若要合并，正确位置是 {@code free-common}，而不是让其中一个借用另一个。
 * <p>
 * 配置要点（与平台一致）：忽略未知字段（上游加字段不该让解析失败）、
 * 按 ISO 处理时间、不把日期写成时间戳数组。
 */
@Component
public class EvalJson {

    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false);

    public ObjectMapper mapper() {
        return mapper;
    }

    public String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON 序列化失败: " + e.getOriginalMessage(), e);
        }
    }

    public byte[] writeBytes(Object value) {
        try {
            return mapper.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON 序列化失败: " + e.getOriginalMessage(), e);
        }
    }

    public JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON 解析失败: " + e.getOriginalMessage(), e);
        }
    }

    /**
     * 解析失败时返回 null 而不是抛异常。
     * <p>
     * 用在"库里的历史数据可能已经损坏"这类场景：一条坏数据不该让整个看板打不开。
     */
    public JsonNode tryRead(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    public JsonNode valueToTree(Object value) {
        return mapper.valueToTree(value);
    }
}
