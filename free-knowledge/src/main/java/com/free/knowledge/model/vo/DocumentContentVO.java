package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 文档原文（规范 Markdown）。
 * <p>
 * 注意：上传文件只保存转换后的 Markdown，不保留原始 PDF/DOCX 二进制；
 * 因此这里返回的是“解析后的原文”，不是原始文件排版。
 */
@Data
@Schema(description = "文档原文")
public class DocumentContentVO {

    private Long documentId;

    private Integer version;

    private String title;

    /** 规范格式，当前只有 markdown */
    private String format;

    /** 原始来源格式：markdown / text / pdf / docx / confluence */
    private String sourceFormat;

    @Schema(description = "规范 Markdown 全文")
    private String content;

    private Integer charCount;

    /** 标题大纲，便于前端做目录 */
    private List<String> outline;

    private LocalDateTime createdAt;
}
