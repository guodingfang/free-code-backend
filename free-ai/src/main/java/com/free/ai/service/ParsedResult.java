package com.free.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.support.AiJson;
import lombok.Builder;
import lombok.Data;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
public class ParsedResult {

    /** full / raw */
    private String type;
    private JsonNode schema;
    private String explanation;
    private List<String> warnings;
    private boolean parseOk;
    private int schemaBytes;
    private String schemaHash;
    private String rawContent;

    public ObjectNode toJson(AiJson aiJson) {
        ObjectNode node = aiJson.mapper().createObjectNode();
        node.put("type", StringUtils.hasText(type) ? type : "raw");
        if (schema != null && !schema.isNull()) {
            node.set("schema", schema);
        }
        node.put("explanation", explanation == null ? "" : explanation);
        node.set("warnings", aiJson.mapper().valueToTree(warnings == null ? List.of() : warnings));
        node.put("parseOk", parseOk);
        // 后端不校验元素结构/组件类型，前端应用前必须自行校验
        node.put("validated", false);
        node.put("schemaBytes", schemaBytes);
        if (StringUtils.hasText(schemaHash)) {
            node.put("schemaHash", schemaHash);
        }
        if ("raw".equals(type) && rawContent != null) {
            node.put("content", rawContent);
        }
        return node;
    }

    public static ParsedResult raw(String content, String warning) {
        List<String> warnings = new ArrayList<>();
        warnings.add(warning);
        return ParsedResult.builder()
                .type("raw")
                .explanation("")
                .warnings(warnings)
                .parseOk(false)
                .schemaBytes(0)
                .rawContent(content == null ? "" : content)
                .build();
    }
}
