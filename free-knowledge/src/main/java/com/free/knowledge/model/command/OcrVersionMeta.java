package com.free.knowledge.model.command;

/**
 * OCR 版本元数据（页数 + 原件定位）。
 * <p>
 * 独立于 {@link DocumentImportCommand}：同步链路不需要它，异步链路在
 * {@code importMarkdown} 之后再补写，避免把 OCR 细节塞进入库命令。
 *
 * @param pageCount 页数（PDF 页数 / 单图 1）
 * @param originalRef GridFS 原件 id
 * @param originalSize 原件字节数
 * @param originalSha256 原件摘要（OCR 缓存 / 去重键）
 */
public record OcrVersionMeta(Integer pageCount, String originalRef,
                             Long originalSize, String originalSha256) {
}
