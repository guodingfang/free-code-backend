package com.free.knowledge.model.vo;

/**
 * 按来源定位查到的已有文档（Confluence 同步判断版本、归档时使用）。
 */
public record SourceDocumentRef(
        Long documentId,
        String code,
        String title,
        String sourceType,
        String sourceRef,
        String sourceSpace,
        String sourceVersion,
        Integer currentVersion,
        String status) {
}
