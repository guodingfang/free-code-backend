package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Schema(description = "知识文档列表项")
public class DocumentVO {

    private Long id;

    private String code;

    private String title;

    private String docType;

    private String sourceType;

    /** 来源定位：upload=原始文件名 / confluence=pageId */
    private String sourceRef;

    /** Confluence spaceKey */
    private String sourceSpace;

    /** 来源版本：confluence=页面版本号 / upload=文件 sha256 前 16 位 */
    private String sourceVersion;

    private Long moduleId;

    private String status;

    private String sensitivity;

    private Long ownerId;

    private String ownerName;

    private List<String> tags;

    private Integer currentVersion;

    /** 当前版本的切块数；没有版本时为 0 */
    private Integer chunkCount;

    /** 当前版本的正文字符数；没有版本时为 0 */
    private Integer charCount;

    /** 当前版本入库状态：pending / chunked / embedded / failed */
    private String ingestStatus;

    /** 当前版本失败原因；成功时为 null */
    private String errorMessage;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
