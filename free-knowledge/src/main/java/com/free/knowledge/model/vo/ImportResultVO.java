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

    /** manual / api / upload / confluence */
    private String sourceType;

    /** 来源定位：upload=原始文件名 / confluence=pageId */
    private String sourceRef;

    /** Confluence spaceKey；manual / upload 为 null */
    private String sourceSpace;

    /** 来源版本：confluence=页面版本号 / upload=文件 sha256 前 16 位 */
    private String sourceVersion;

    /** 内容 hash 未变化，未创建新版本 */
    private Boolean unchanged;

    /** 异步 OCR 任务 id；同步返回时为 null */
    private Long taskId;

    /** true 表示正文还在识别中（version=0、ingestStatus=pending），前端应轮询任务 */
    private Boolean ocrPending;

    /** OCR 页数（PDF 页数 / 单图 1）；非 OCR 文档为 null */
    private Integer pageCount;
}
