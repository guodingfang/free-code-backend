package com.free.knowledge.convert;

import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqDocumentVersion;
import com.free.knowledge.model.vo.ChunkVO;
import com.free.knowledge.model.vo.DocumentDetailVO;
import com.free.knowledge.model.vo.DocumentVO;
import com.free.knowledge.model.vo.DocumentVersionVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.service.support.KnowledgeConstants;
import org.mapstruct.AfterMapping;
import org.mapstruct.Context;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.Mappings;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;

/**
 * 文档相关实体到 VO 的投影。
 * <p>
 * 只负责字段搬运与空值默认值；版本集合、切块集合、关联列表等由 service 装配，
 * 跨服务回填（名称、stale）也不在这里处理。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface DocumentConverter {

    /** 列表项：切块数 / 字符数等派生字段来自当前版本 */
    @Mappings({
            @Mapping(target = "id", source = "document.id"),
            @Mapping(target = "createdAt", source = "document.createdAt"),
            @Mapping(target = "updatedAt", source = "document.updatedAt"),
            @Mapping(target = "tags",
                    expression = "java(document.getTags() == null ? java.util.List.of() : document.getTags())"),
            @Mapping(target = "currentVersion", source = "document.currentVersion",
                    defaultExpression = "java(0)"),
            @Mapping(target = "chunkCount",
                    expression = "java(currentVersion == null || currentVersion.getChunkCount() == null"
                            + " ? 0 : currentVersion.getChunkCount())"),
            @Mapping(target = "charCount",
                    expression = "java(currentVersion == null || currentVersion.getCharCount() == null"
                            + " ? 0 : currentVersion.getCharCount())"),
            @Mapping(target = "ingestStatus",
                    expression = "java(currentVersion == null ? null : currentVersion.getIngestStatus())"),
            @Mapping(target = "errorMessage",
                    expression = "java(currentVersion == null ? null : currentVersion.getErrorMessage())")
    })
    DocumentVO toVO(RqDocument document, RqDocumentVersion currentVersion);

    /** 详情：嵌套版本由 MapStruct 调用 {@link #toVersionVO}；四个集合由 service 填充 */
    @Mappings({
            @Mapping(target = "id", source = "document.id"),
            @Mapping(target = "createdAt", source = "document.createdAt"),
            @Mapping(target = "updatedAt", source = "document.updatedAt"),
            @Mapping(target = "tags",
                    expression = "java(document.getTags() == null ? java.util.List.of() : document.getTags())"),
            @Mapping(target = "currentVersion", source = "currentVersion"),
            @Mapping(target = "versions", ignore = true),
            @Mapping(target = "chunks", ignore = true),
            @Mapping(target = "pageLinks", ignore = true),
            @Mapping(target = "metricLinks", ignore = true)
    })
    DocumentDetailVO toDetailVO(RqDocument document, RqDocumentVersion currentVersion);

    @Mapping(target = "hasOriginal", ignore = true)
    DocumentVersionVO toVersionVO(RqDocumentVersion version);

    /**
     * 原件是否存在只暴露布尔值：GridFS id 不给前端，避免把内部存储当作可猜测的下载地址。
     */
    @AfterMapping
    default void applyOriginalFlag(@MappingTarget DocumentVersionVO vo, RqDocumentVersion version) {
        String ref = version.getOriginalRef();
        vo.setHasOriginal(ref != null && !ref.isBlank());
    }

    /** 切块：预览截断与对外 embedding 状态在 {@link #applyChunkPreview} 中处理 */
    @Mappings({
            @Mapping(target = "text", expression = "java(chunk.getText() == null ? \"\" : chunk.getText())"),
            @Mapping(target = "metricCodes",
                    expression = "java(chunk.getMetricCodes() == null ? java.util.List.of() : chunk.getMetricCodes())"),
            @Mapping(target = "embeddingStatus", source = "chunk.embeddingStatus",
                    qualifiedByName = "externalEmbeddingStatus"),
            @Mapping(target = "truncated", ignore = true)
    })
    ChunkVO toChunkVO(RqChunk chunk, @Context boolean preview);

    @AfterMapping
    default void applyChunkPreview(@MappingTarget ChunkVO vo, RqChunk chunk, @Context boolean preview) {
        String text = vo.getText() == null ? "" : vo.getText();
        boolean truncated = preview && text.length() > CHUNK_PREVIEW_CHARS;
        vo.setText(truncated ? text.substring(0, CHUNK_PREVIEW_CHARS) + "…" : text);
        vo.setTruncated(truncated);
    }

    @Mappings({
            @Mapping(target = "documentId", source = "version.documentId"),
            @Mapping(target = "code", source = "document.code"),
            @Mapping(target = "pageCount", source = "version.pageCount"),
            @Mapping(target = "unchanged", ignore = true),
            // 异步 OCR 才有的字段，由调用方按需 set
            @Mapping(target = "taskId", ignore = true),
            @Mapping(target = "ocrPending", ignore = true)
    })
    ImportResultVO toImportResult(RqDocument document, RqDocumentVersion version);

    @Named("externalEmbeddingStatus")
    default String externalEmbeddingStatus(String status) {
        return KnowledgeConstants.EMBEDDING_NONE.equals(status)
                ? KnowledgeConstants.EMBEDDING_SKIPPED
                : status;
    }

    /** 详情预览的单块字符上限 */
    int CHUNK_PREVIEW_CHARS = 500;
}
