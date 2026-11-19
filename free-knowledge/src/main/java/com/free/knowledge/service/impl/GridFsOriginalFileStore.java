package com.free.knowledge.service.impl;

import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.service.OriginalFileStore;
import com.free.knowledge.util.HashUtils;
import com.mongodb.client.gridfs.model.GridFSFile;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.gridfs.GridFsResource;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

/**
 * 基于 MongoDB GridFS 的原件存储。
 * <p>
 * 只保存 OCR 场景的原件（扫描件 PDF / 图片）；metadata 里带 documentId + version，
 * 便于按版本批量删除，也便于排查孤儿文件。
 */
@Slf4j
@Service
public class GridFsOriginalFileStore implements OriginalFileStore {

    private static final String META_DOCUMENT_ID = "documentId";
    private static final String META_VERSION = "version";

    private final GridFsTemplate gridFsTemplate;
    private final KnowledgeProperties properties;

    public GridFsOriginalFileStore(@Qualifier("ocrGridFsTemplate") GridFsTemplate gridFsTemplate,
                                   KnowledgeProperties properties) {
        this.gridFsTemplate = gridFsTemplate;
        this.properties = properties;
    }

    @Override
    public StoredOriginal store(byte[] content, String fileName, String contentType,
                                Long documentId, Integer version) {
        String sha256 = HashUtils.sha256(content);
        Document meta = new Document()
                .append(META_DOCUMENT_ID, documentId)
                .append(META_VERSION, version)
                .append("sha256", sha256)
                .append("source", "ocr");
        // 注意：第 4 个参数要传 metadata（Document）本身。
        // 传 GridFSUploadOptions 会被整体序列化进 metadata，导致 metadata.documentId
        // 被包一层 —— 之后 deleteByDocument 的查询就永远命中不到（踩过）。
        ObjectId id = gridFsTemplate.store(new ByteArrayInputStream(content),
                safeFileName(fileName), contentType, meta);
        return new StoredOriginal(id.toHexString(), content.length, sha256);
    }

    @Override
    public Optional<byte[]> load(String ref) {
        Optional<InputStream> stream = openStream(ref);
        if (stream.isEmpty()) {
            return Optional.empty();
        }
        try (InputStream in = stream.get()) {
            return Optional.of(in.readAllBytes());
        } catch (IOException e) {
            log.warn("读取 OCR 原件失败: ref={}, error={}", ref, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<InputStream> openStream(String ref) {
        if (ref == null || ref.isBlank()) {
            return Optional.empty();
        }
        GridFSFile file = findOne(ref);
        if (file == null) {
            return Optional.empty();
        }
        GridFsResource resource = gridFsTemplate.getResource(file);
        if (!resource.exists()) {
            return Optional.empty();
        }
        try {
            return Optional.of(resource.getInputStream());
        } catch (IOException e) {
            log.warn("打开 OCR 原件流失败: ref={}, error={}", ref, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public void delete(String ref) {
        if (ref == null || ref.isBlank()) {
            return;
        }
        try {
            gridFsTemplate.delete(Query.query(Criteria.where("_id").is(objectId(ref))));
        } catch (RuntimeException e) {
            // 原件是辅助数据：删不掉只告警，不影响文档删除本身
            log.warn("删除 OCR 原件失败: ref={}, error={}", ref, e.getMessage());
        }
    }

    @Override
    public void deleteByDocument(Long documentId, Integer version) {
        if (documentId == null) {
            return;
        }
        Query query = new Query(Criteria.where("metadata." + META_DOCUMENT_ID).is(documentId));
        if (version != null) {
            query.addCriteria(Criteria.where("metadata." + META_VERSION).is(version));
        }
        try {
            gridFsTemplate.delete(query);
        } catch (RuntimeException e) {
            log.warn("批量删除 OCR 原件失败: documentId={}, version={}, error={}",
                    documentId, version, e.getMessage());
        }
    }

    /** 开关关闭时不保存原件，调用方据此跳过 store */
    public boolean isEnabled() {
        return properties.getOcr().isStoreOriginal();
    }

    private GridFSFile findOne(String ref) {
        ObjectId id = objectId(ref);
        if (id == null) {
            return null;
        }
        return gridFsTemplate.findOne(Query.query(Criteria.where("_id").is(id)));
    }

    private ObjectId objectId(String ref) {
        if (ref == null || ref.isBlank() || !ObjectId.isValid(ref)) {
            return null;
        }
        return new ObjectId(ref);
    }

    private String safeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "original";
        }
        String cleaned = fileName.replaceAll("[\\p{Cntrl}\"/\\\\]", "_").trim();
        if (cleaned.isBlank()) {
            return "original";
        }
        return cleaned.length() > 120 ? cleaned.substring(cleaned.length() - 120) : cleaned;
    }
}
