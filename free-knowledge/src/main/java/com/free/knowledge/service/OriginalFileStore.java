package com.free.knowledge.service;

import java.io.InputStream;
import java.util.Optional;

/**
 * 扫描件 / 图片原件存储。
 * <p>
 * 为什么需要：OCR 是「同步一次算完」时不落地也无所谓，但一旦要异步重试、重新识别（换引擎）、
 * 或者让用户回看原页，就必须留一份原件。原件只存扫描件与图片，
 * 数字 PDF / DOCX / Markdown 仍然不落盘（它们能被原文完整还原）。
 * <p>
 * 实现放在 Mongo GridFS（bucket 名可配），跟着文档生命周期走：删除文档时一并删除。
 */
public interface OriginalFileStore {

    /**
     * 保存原件。
     *
     * @param content     原始字节
     * @param fileName    原始文件名（仅用于 GridFS metadata）
     * @param contentType MIME
     * @param documentId  所属文档
     * @param version     所属版本
     * @return 存储结果；ref 写回 {@code rq_document_version.original_ref}
     */
    StoredOriginal store(byte[] content, String fileName, String contentType,
                         Long documentId, Integer version);

    /** 按 ref 读取全部字节；不存在返回空 */
    Optional<byte[]> load(String ref);

    /** 按 ref 打开流（大文件用，避免整份进内存两次）；不存在返回空 */
    Optional<InputStream> openStream(String ref);

    /** 删除；不存在或失败不抛异常（只在日志里记） */
    void delete(String ref);

    /** 删除某文档某版本的全部原件（重新 OCR / 删除文档时用） */
    void deleteByDocument(Long documentId, Integer version);

    /**
     * 存储结果。
     *
     * @param ref    GridFS id 字符串
     * @param size   字节数
     * @param sha256 内容摘要（OCR 缓存 / 去重键）
     */
    record StoredOriginal(String ref, long size, String sha256) {
    }
}
