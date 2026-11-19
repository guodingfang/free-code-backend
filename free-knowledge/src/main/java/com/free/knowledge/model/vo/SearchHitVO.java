package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "知识检索命中")
public class SearchHitVO {

    private Long chunkId;

    private Long documentId;

    private String documentCode;

    private String documentTitle;

    private Integer version;

    private Integer chunkNo;

    private String chunkType;

    private String headingPath;

    /** 起始页（1 起）；非 OCR 文档为 null。与 citations[].pageNo 同一口径 */
    private Integer pageNo;

    /** 结束页（1 起）；跨页块取最大值 */
    private Integer pageEnd;

    /** 单行摘要，最多 300 字符；纯文本，不含 HTML */
    private String snippet;

    /** 在 snippet 中命中的查询词，前端转义后自行高亮 */
    private List<String> highlights;

    private Integer textLen;

    private List<String> metricCodes;

    private String sensitivity;

    /** MySQL FULLTEXT 相关度，仅用于排序参考 */
    private Double score;
}
