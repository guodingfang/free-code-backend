package com.free.knowledge.model.dto;

import java.util.List;

/**
 * {@code document_ocr} 任务的 payload。
 * <p>
 * 任务只带「去哪里拿原件、按什么参数识别、结果写到哪个文档」，
 * 不带正文本身（正文可能几十 MB，塞进 rq_task.payload_json 会拖垮队列表）。
 *
 * @param documentId 暂存文档 id（已存在，status=draft）
 * @param originalRef GridFS 原件 id
 * @param originalSize 原件字节数
 * @param originalSha256 原件摘要
 * @param fileName 原始文件名（用于判断 PDF / 图片）
 * @param contentType MIME
 * @param parserId 预期解析器（pdf-ocr / image-ocr），仅用于记录与校验
 * @param lang 识别语言
 * @param dpi PDF 渲染 DPI（快照当时的配置，便于复现）
 * @param pageMarkers 是否在正文里插入页标记
 * @param title 文档标题（OCR 完成后写回）
 * @param docType 文档类型
 * @param sensitivity 密级
 * @param tags 标签
 * @param moduleId 归属模块
 */
public record DocumentOcrPayload(
        Long documentId,
        String originalRef,
        Long originalSize,
        String originalSha256,
        String fileName,
        String contentType,
        String parserId,
        String lang,
        Integer dpi,
        Boolean pageMarkers,
        String title,
        String docType,
        String sensitivity,
        List<String> tags,
        Long moduleId) {

    public DocumentOcrPayload {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
