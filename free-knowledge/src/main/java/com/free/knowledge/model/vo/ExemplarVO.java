package com.free.knowledge.model.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.free.knowledge.model.document.GenExemplarDoc;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 生成范例池条目视图。
 * <p>
 * list / search 只返回元数据（{@code schema} 为 null，避免把整份 PageSchema 拉进列表）；
 * detail 额外带回完整 {@code schema}，用于排查「这条范例长什么样」。
 */
@Data
@Builder
public class ExemplarVO {

    private String id;
    /** 需求原文（清洗掉注入段后的内容） */
    private String prompt;
    /** 页面摘要（与 rq_page_index.summary 同口径） */
    private String summary;
    private Long moduleId;
    /** 来源：user / eval / unknown */
    private String source;
    private String scene;
    private String sourceRunId;
    private List<String> elementTypes;
    private List<String> apiCodes;
    private List<String> dictTypes;
    private List<String> variableCodes;
    private List<String> dataSourceCodes;
    private Integer componentCount;
    private Double quality;
    private Integer hitCount;
    private Boolean enabled;
    private LocalDateTime createdAt;
    private LocalDateTime lastHitAt;
    /** schema 指纹；仅 detail 返回（list / search 不序列化该字段） */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String schemaHash;
    /** 完整 PageSchema；仅 detail 返回（list / search 不序列化该字段，避免响应过大） */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Object schema;

    /** 文档 → 视图；list / search 传 includeSchema=false，detail 传 true。 */
    public static ExemplarVO from(GenExemplarDoc doc, boolean includeSchema) {
        if (doc == null) {
            return null;
        }
        return ExemplarVO.builder()
                .id(doc.getId())
                .prompt(doc.getPrompt())
                .summary(doc.getSummary())
                .moduleId(doc.getModuleId())
                .source(doc.getSource())
                .scene(doc.getScene())
                .sourceRunId(doc.getSourceRunId())
                .elementTypes(doc.getElementTypes())
                .apiCodes(doc.getApiCodes())
                .dictTypes(doc.getDictTypes())
                .variableCodes(doc.getVariableCodes())
                .dataSourceCodes(doc.getDataSourceCodes())
                .componentCount(doc.getComponentCount())
                .quality(doc.getQuality())
                .hitCount(doc.getHitCount())
                .enabled(doc.getEnabled())
                .createdAt(doc.getCreatedAt())
                .lastHitAt(doc.getLastHitAt())
                .schemaHash(includeSchema ? doc.getSchemaHash() : null)
                .schema(includeSchema ? doc.getSchema() : null)
                .build();
    }
}
