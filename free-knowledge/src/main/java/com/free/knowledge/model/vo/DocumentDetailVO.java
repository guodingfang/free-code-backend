package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 知识文档详情。
 * <p>
 * 与列表不同，这里的 {@code currentVersion} 是当前版本的完整对象；
 * 切块只返回预览（最多 200 条、单条截断），完整切块走 {@code POST /documents/chunks}。
 */
@Data
@Schema(description = "知识文档详情")
public class DocumentDetailVO {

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

    /** 当前版本的完整信息；尚未成功入库时为 null */
    private DocumentVersionVO currentVersion;

    /** 全部版本，按版本号倒序 */
    private List<DocumentVersionVO> versions;

    /** 当前版本的切块预览（最多 200 条） */
    private List<ChunkVO> chunks;

    /** 关联页面（含 relationType / confidence / source） */
    private List<DocPageLinkVO> pageLinks;

    /** 关联指标（含 metricCode / metricName / evidenceChunkId） */
    private List<DocMetricLinkVO> metricLinks;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
