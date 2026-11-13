package com.free.ai.service.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.free.ai.support.AiJson;
import com.free.ai.validation.ValidationResult;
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
    /** 仅页面场景：后端是否完成结构与引用校验 */
    private Boolean validated;
    /** 仅页面场景：校验明细（同时写进 done.result.validation） */
    private ValidationResult validation;

    public ObjectNode toJson(AiJson aiJson) {
        ObjectNode node = aiJson.mapper().createObjectNode();
        node.put("type", StringUtils.hasText(type) ? type : "raw");
        if (schema != null && !schema.isNull()) {
            node.set("schema", schema);
        }
        node.put("explanation", explanation == null ? "" : explanation);
        node.set("warnings", aiJson.mapper().valueToTree(warnings == null ? List.of() : warnings));
        node.put("parseOk", parseOk);
        // 只有页面场景完成校验后才可能为 true；结构+引用通过不担保渲染/业务语义
        node.put("validated", Boolean.TRUE.equals(validated));
        if (validation != null) {
            node.set("validation", aiJson.valueToTree(validation));
        }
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
