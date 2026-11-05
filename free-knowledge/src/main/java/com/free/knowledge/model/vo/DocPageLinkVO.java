package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Schema(description = "文档与页面关联")
public class DocPageLinkVO {

    private Long id;

    private Long documentId;

    private Integer docVersion;

    private Long pageId;

    /** 页面名称，来自 free-page；解析不到时为 null */
    private String pageName;

    private Integer pageVersion;

    private String relationType;

    private BigDecimal confidence;

    private String source;

    /** 目标页面已删除 / 未部署 / 暂时不可达 */
    private Boolean stale;

    /** missing（确认不存在）/ unreachable（free-page 暂时不可达）；stale=false 时为 null */
    private String staleReason;

    private LocalDateTime createdAt;
}
