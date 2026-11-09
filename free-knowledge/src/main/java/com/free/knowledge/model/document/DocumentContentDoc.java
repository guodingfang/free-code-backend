package com.free.knowledge.model.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 原始 Markdown 与解析块（Mongo {@code rq_doc_contents}）。
 * <p>
 * 原始内容不可变：同一 (documentId, version) 只写一次；重建索引只读本集合，
 * 不重新接收前端内容。
 */
@Data
@Document("rq_doc_contents")
@CompoundIndex(name = "uk_doc_version", def = "{'documentId': 1, 'version': 1}", unique = true)
public class DocumentContentDoc {

    @Id
    private String id;

    private Long documentId;

    private Integer version;

    /** 规范格式，当前只有 markdown */
    private String format;

    /** 原始来源格式：markdown / text / pdf / docx / confluence（旧文档为 null） */
    private String sourceFormat;

    private String rawText;

    private List<DocumentBlock> blocks;

    /** 每个标题的完整路径，便于详情页展示文档结构 */
    private List<String> outline;

    private String contentHash;

    private String parserVersion;

    private LocalDateTime createdAt;
}
