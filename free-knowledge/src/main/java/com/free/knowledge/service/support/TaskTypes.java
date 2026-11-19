package com.free.knowledge.service.support;

import java.util.Set;

/**
 * P2-3 任务类型。
 */
public final class TaskTypes {

    public static final String DOCUMENT_REINDEX = "document_reindex";
    public static final String DOCUMENT_IMPORT = "document_import";
    public static final String DOCUMENT_OCR = "document_ocr";
    public static final String EMBEDDING_REBUILD = "embedding_rebuild";
    public static final String PAGE_INDEX_REBUILD = "page_index_rebuild";

    public static final Set<String> ALL = Set.of(
            DOCUMENT_REINDEX, DOCUMENT_IMPORT, DOCUMENT_OCR,
            EMBEDDING_REBUILD, PAGE_INDEX_REBUILD);

    private TaskTypes() {
    }
}
