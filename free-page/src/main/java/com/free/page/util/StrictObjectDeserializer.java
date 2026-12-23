package com.free.page.util;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 严格 JSON 对象反序列化：顶层只接受 {@code {...}}（拒绝数组 / 字符串 / 数字）。
 * <p>
 * 模块级能力配置（{@code extensionConfigs}）按「按能力 id 索引的普通 JSON 对象」存取；
 * 内部结构完全自由（允许嵌套数组 / 对象 / 数字 / 布尔），后端不解析、不校验。
 * 显式 {@code null} 返回 null（等价于没传，update 不修改）。
 */
public class StrictObjectDeserializer extends JsonDeserializer<Map<String, Object>> {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    @Override
    public Map<String, Object> deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.hasToken(JsonToken.START_OBJECT)) {
            throw JsonMappingException.from(parser, "必须是 JSON 对象");
        }
        return context.readValue(parser, context.getTypeFactory().constructType(MAP_TYPE));
    }

    @Override
    public Map<String, Object> getNullValue(DeserializationContext context) {
        return null;
    }
}
