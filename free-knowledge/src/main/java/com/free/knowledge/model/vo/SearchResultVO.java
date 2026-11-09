package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(description = "知识检索结果")
public class SearchResultVO {

    private String query;

    private String mode;

    /** 是否实际使用了向量召回；keyword 与向量降级时为 false */
    private Boolean vectorUsed;

    private Integer total;

    /** 关键词召回结果；为空时 fallback=true */
    private List<SearchHitVO> list;

    /** 与 list 一一对应的引用，便于直接回传前端 / LLM */
    private List<CitationVO> citations;

    /** 无命中时为 true，前端可提示放宽筛选条件；P0 不做二次召回 */
    private Boolean fallback;
}
