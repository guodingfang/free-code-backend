package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "文档导入结果")
public class ImportResultVO {

    private Long documentId;

    /** 文档编码（DOC-{id}），创建后不可改 */
    private String code;

    private Integer version;

    private Integer charCount;

    private Integer headingCount;

    private Integer chunkCount;

    /** pending / chunked / embedded / failed */
    private String ingestStatus;

    /** 失败原因；成功时为 null */
    private String errorMessage;
}
