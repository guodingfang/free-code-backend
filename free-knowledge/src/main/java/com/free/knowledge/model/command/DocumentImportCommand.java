package com.free.knowledge.model.command;

import com.free.knowledge.model.dto.DocumentImportDTO;
import com.free.knowledge.service.support.KnowledgeConstants;
import com.free.knowledge.service.support.MarkdownParser;

import java.util.List;

/**
 * 统一入库命令：所有入口（粘贴 / 上传 / Confluence）都先把文档转成规范 Markdown，
 * 再交给 {@code DocumentService.importMarkdown} 入库。
 * <p>
 * docType / sensitivity / tags 为 null 表示「调用方未提供」，更新已有文档时不覆盖原值。
 */
public record DocumentImportCommand(
        Long documentId,
        String title,
        Long moduleId,
        String docType,
        List<String> tags,
        String sensitivity,
        String markdown,
        String parserId,
        String parserVersion,
        String sourceType,
        String sourceRef,
        String sourceSpace,
        String sourceVersion,
        boolean recordJob) {

    public static DocumentImportCommand manual(DocumentImportDTO dto) {
        return new DocumentImportCommand(
                dto.getDocumentId(),
                dto.getTitle(),
                dto.getModuleId(),
                dto.getDocType(),
                dto.getTags(),
                dto.getSensitivity(),
                dto.getContentMd(),
                "markdown",
                MarkdownParser.PARSER_VERSION,
                KnowledgeConstants.SOURCE_MANUAL,
                null,
                null,
                null,
                true);
    }
}
