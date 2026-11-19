package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 文档版本（rq_document_version）。
 * <p>
 * 每次内容变化新建一行；{@code contentHash} 由正文 + 解析器/切块器版本组成，
 * 相同内容重复导入时直接返回已有版本（幂等）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("rq_document_version")
public class RqDocumentVersion extends BaseEntity {

    private Long documentId;

    private Integer version;

    /** Mongo rq_doc_contents._id */
    private String contentRef;

    private String contentHash;

    private Integer charCount;

    private Integer headingCount;

    private Integer chunkCount;

    /** 页数：PDF 页数 / 单图 1 / 其它 NULL（只有 OCR 场景有值） */
    private Integer pageCount;

    private String parserVersion;

    private String chunkerVersion;

    /** GridFS 原件 id（bucket rq_doc_originals）；非 OCR 文档为 null */
    private String originalRef;

    private Long originalSize;

    /** 原件 sha256，OCR 缓存 / 去重键 */
    private String originalSha256;

    /** pending / chunked / embedded / failed */
    private String ingestStatus;

    private String errorMessage;

    private Long operatorId;

    private String operator;

    @TableLogic
    private Integer deleted;
}
