package com.free.ai.model.dto;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 场景上下文。
 * <p>
 * 页面场景使用 pageSchema / selectedElementId / componentCatalog / schemaContract；
 * 接口、结构、Mock、契约、文案、动作、变量、字典、诊断、样式集等场景使用各自的
 * 顶层字段（如 apiDraftSchema、structureSchema、mockSchema 等）。这些字段无法穷举，
 * 因此用 {@link JsonAnySetter} 原样保留，并在拼 prompt 时整体序列化给模型。
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ChatContextDTO {

    /** 页面场景：前端上传的当前/空白 PageSchema，后端当作不透明 JSON */
    private JsonNode pageSchema;

    /** page_modify 时优先只改该子树 */
    private String selectedElementId;

    /** 可选：可用组件目录，[{type,name}] */
    private JsonNode componentCatalog;

    /** 可选：前端补充的 schema 说明，作为资料而非系统指令 */
    private String schemaContract;

    private String locale;

    /** 非页面场景的上下文字段，原样透传给模型 */
    private final Map<String, JsonNode> extra = new LinkedHashMap<>();

    @JsonAnySetter
    public void putExtra(String name, JsonNode value) {
        if (name != null && value != null) {
            extra.put(name, value);
        }
    }

    @JsonAnyGetter
    public Map<String, JsonNode> getExtra() {
        return extra;
    }
}
