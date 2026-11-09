package com.free.knowledge.parser;

import java.nio.charset.StandardCharsets;

/**
 * 解析输入。
 *
 * @param content   原始字节；Confluence 为 storage XHTML 的 UTF-8 字节
 * @param fileName  原始文件名（上传）或合成文件名（Confluence）
 * @param mediaType 浏览器上报的 Content-Type，只作为线索
 * @param origin    来源，用于区分上传与 Confluence
 * @param titleHint 解析器可提供的标题线索（如 Confluence 页面标题）
 */
public record ParseInput(
        byte[] content,
        String fileName,
        String mediaType,
        Origin origin,
        String titleHint) {

    public enum Origin {
        UPLOAD,
        CONFLUENCE
    }

    public static ParseInput upload(byte[] content, String fileName, String mediaType) {
        return new ParseInput(content, fileName, mediaType, Origin.UPLOAD, null);
    }

    public static ParseInput confluence(String storageXhtml, String pageId, String pageTitle) {
        String body = storageXhtml == null ? "" : storageXhtml;
        return new ParseInput(body.getBytes(StandardCharsets.UTF_8),
                "page-" + pageId + ".xhtml",
                "application/xhtml+xml",
                Origin.CONFLUENCE,
                pageTitle);
    }

    public String extension() {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
    }

    public int size() {
        return content == null ? 0 : content.length;
    }
}
