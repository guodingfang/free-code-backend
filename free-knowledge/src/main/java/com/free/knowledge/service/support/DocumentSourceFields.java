package com.free.knowledge.service.support;

import com.free.knowledge.model.command.DocumentImportCommand;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;

/**
 * 文档来源字段的归一、恢复与结果填充。
 * <p>
 * 从 {@code DocumentServiceImpl} 抽出，避免导入主流程被来源追踪细节淹没。
 */
public final class DocumentSourceFields {

    private DocumentSourceFields() {
    }

    public static void applyTracking(RqDocument document, DocumentImportCommand command,
                                     String sourceType) {
        if (KnowledgeConstants.SOURCE_MANUAL.equals(sourceType)) {
            return;
        }
        String existing = document.getSourceType();
        if (!isBlank(existing)
                && !KnowledgeConstants.SOURCE_MANUAL.equals(existing)
                && !existing.equals(sourceType)) {
            return;
        }
        document.setSourceType(sourceType);
        if (command.sourceRef() != null) {
            document.setSourceRef(truncate(trimToNull(command.sourceRef()), 255));
        }
        if (command.sourceSpace() != null) {
            document.setSourceSpace(truncate(trimToNull(command.sourceSpace()), 64));
        }
        if (command.sourceVersion() != null) {
            document.setSourceVersion(truncate(trimToNull(command.sourceVersion()), 64));
        }
    }

    public static void reactivateIfArchived(RqDocument document) {
        if (KnowledgeConstants.STATUS_ARCHIVED.equals(document.getStatus())) {
            document.setStatus(KnowledgeConstants.STATUS_ACTIVE);
        }
    }

    public static void fillResult(ImportResultVO result, RqDocument document) {
        result.setSourceType(document.getSourceType());
        result.setSourceRef(document.getSourceRef());
        result.setSourceSpace(document.getSourceSpace());
        result.setSourceVersion(document.getSourceVersion());
    }

    public static SourceDocumentRef toRef(RqDocument document) {
        return new SourceDocumentRef(
                document.getId(),
                document.getCode(),
                document.getTitle(),
                document.getSourceType(),
                document.getSourceRef(),
                document.getSourceSpace(),
                document.getSourceVersion(),
                document.getCurrentVersion(),
                document.getStatus());
    }

    public static String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
