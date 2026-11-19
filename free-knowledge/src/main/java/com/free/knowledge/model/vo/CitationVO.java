package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "检索引用，可直接展示给用户")
public class CitationVO {

    private Long chunkId;

    private Long documentId;

    private String documentTitle;

    private Integer version;

    private String headingPath;

    /** 起始页（1 起）；非 OCR 文档为 null。前端据此跳转原页 */
    private Integer pageNo;

    /** 纯文本摘要（≤300 字，超长以 … 结尾），与检索命中项一致 */
    private String snippet;

    private Double score;
}
