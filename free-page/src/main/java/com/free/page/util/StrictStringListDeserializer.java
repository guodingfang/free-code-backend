package com.free.page.util;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 严格字符串数组反序列化：只接受 JSON 数组，元素只能是字符串（或 null）。
 * <p>
 * Jackson 默认会把数组里的数字 / 布尔值强转成字符串；扩展能力 id 是开放契约，
 * 但类型必须明确，避免 {@code 123} 被悄悄保存成 {@code "123"}。非字符串元素
 * 抛出反序列化异常，由全局异常处理返回 1001。
 */
public class StrictStringListDeserializer extends JsonDeserializer<List<String>> {

    @Override
    public List<String> deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.hasToken(JsonToken.START_ARRAY)) {
            throw JsonMappingException.from(parser, "必须是字符串数组");
        }
        List<String> values = new ArrayList<>();
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            JsonToken token = parser.currentToken();
            if (token == JsonToken.VALUE_STRING) {
                values.add(parser.getText());
            } else if (token == JsonToken.VALUE_NULL) {
                values.add(null);
            } else {
                throw JsonMappingException.from(parser, "数组元素必须是字符串");
            }
        }
        return values;
    }
}
