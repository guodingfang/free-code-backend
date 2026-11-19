package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.client.chat.ChatMessage;
import com.free.ai.model.document.AiImageDoc;
import com.free.ai.service.AiImageService;
import com.free.ai.support.AiImageFormats;
import com.free.ai.support.HashUtils;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.mongodb.client.gridfs.model.GridFSFile;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.gridfs.GridFsResource;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 参考图实现：Mongo {@code ai_images} 存元数据，GridFS 存二进制。
 * <p>
 * 为什么是 GridFS：free-ai 没有 MySQL（只有 Mongo + Redis），4MB 的二进制放进 Redis 会拖垮内存、
 * 放本地磁盘则多实例各存一份。GridFS 是 Mongo 自带能力，且能享受 TTL 自动清理。
 */
@Slf4j
@Service
public class AiImageServiceImpl implements AiImageService {

    /** 组装 data URL 时单张图的大小上限兜底，避免误配超大图把请求体撑爆 */
    private static final long HARD_MAX_BYTES = 20L * 1024 * 1024;
    private static final int MAX_NAME_LENGTH = 120;

    /**
     * 显式禁止模型把图片地址写进产物。
     * <p>
     * imageId 是 7 天后失效的内部 id，一旦被当成图片地址写进 PageSchema，
     * 页面就会带着一个必失效的引用上线 —— 这个提示是防线之一，端到端测试还有一道检查。
     */
    private static final String IMAGE_ONLY_REFERENCE_HINT = """


            （附带的图片仅用于理解需求：布局、控件、文案、配色。
            不要把图片地址、imageId 或任何 data: URL 写进 PageSchema；
            页面内需要的图片请使用占位 URL 或留空。）""";

    private final GridFsTemplate gridFsTemplate;
    private final MongoTemplate mongoTemplate;
    private final AiProperties properties;

    public AiImageServiceImpl(@Qualifier("aiImageGridFsTemplate") GridFsTemplate gridFsTemplate,
                              MongoTemplate mongoTemplate,
                              AiProperties properties) {
        this.gridFsTemplate = gridFsTemplate;
        this.mongoTemplate = mongoTemplate;
        this.properties = properties;
    }

    @Override
    public boolean isEnabled() {
        return properties.getImages().isEnabled();
    }

    @Override
    public AiImageDoc upload(byte[] content, String filename, String contentType, Long userId) {
        AiProperties.Images config = properties.getImages();
        if (!config.isEnabled()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "AI 图片输入未启用（ai.images.enabled=false）");
        }
        if (content == null || content.length == 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "图片内容为空");
        }
        if (config.getMaxBytes() > 0 && content.length > config.getMaxBytes()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "图片超过上限 " + (config.getMaxBytes() / 1024 / 1024) + "MB");
        }
        String format = AiImageFormats.detect(content);
        if (format == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "仅支持 png / jpeg 图片（按文件内容判断，不认扩展名）");
        }
        int[] size = AiImageFormats.readSize(content);
        if (size == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "图片损坏或无法读取尺寸");
        }
        long pixels = (long) size[0] * size[1];
        if (config.getMaxPixels() > 0 && pixels > config.getMaxPixels()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "图片像素数超过上限（" + pixels + " > " + config.getMaxPixels() + "）");
        }

        String sha256 = HashUtils.sha256Hex(content);
        String mime = AiImageFormats.mimeType(format);
        Document meta = new Document()
                .append("userId", userId)
                .append("sha256", sha256);
        ObjectId gridFsId = gridFsTemplate.store(
                new ByteArrayInputStream(content), safeFilename(filename), mime, meta);

        LocalDateTime now = LocalDateTime.now();
        AiImageDoc doc = new AiImageDoc();
        doc.setUserId(userId);
        doc.setFilename(safeFilename(filename));
        // 以实际内容为准，不信任上传时的 Content-Type
        doc.setContentType(mime);
        doc.setSize((long) content.length);
        doc.setSha256(sha256);
        doc.setWidth(size[0]);
        doc.setHeight(size[1]);
        doc.setGridFsId(gridFsId.toHexString());
        doc.setCreatedAt(now);
        doc.setExpiresAt(now.plus(config.getTtl()));
        return mongoTemplate.insert(doc);
    }

    @Override
    public AiImageDoc findOwned(String imageId, Long userId) {
        if (imageId == null || imageId.isBlank() || userId == null) {
            return null;
        }
        Query query = Query.query(Criteria.where("id").is(imageId).and("userId").is(userId));
        return mongoTemplate.findOne(query, AiImageDoc.class);
    }

    @Override
    public byte[] loadBytes(String imageId, Long userId) {
        AiImageDoc doc = findOwned(imageId, userId);
        if (doc == null) {
            return null;
        }
        return readGridFs(doc.getGridFsId());
    }

    @Override
    public List<Map<String, Object>> contentParts(List<String> imageIds, Long userId) {
        if (imageIds == null || imageIds.isEmpty()) {
            return List.of();
        }
        AiProperties.Images config = properties.getImages();
        if (!config.isEnabled()) {
            log.warn("收到 imageIds 但 ai.images.enabled=false，已忽略并退化为纯文本: count={}",
                    imageIds.size());
            return List.of();
        }
        if (config.getMaxCount() > 0 && imageIds.size() > config.getMaxCount()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "一次最多传 " + config.getMaxCount() + " 张图片，当前 " + imageIds.size() + " 张");
        }

        List<Map<String, Object>> parts = new ArrayList<>(imageIds.size());
        for (String imageId : imageIds) {
            AiImageDoc doc = findOwned(imageId, userId);
            if (doc == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "图片不存在或已过期，请重新上传");
            }
            byte[] bytes = readGridFs(doc.getGridFsId());
            if (bytes == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "图片内容已丢失，请重新上传");
            }
            if (bytes.length > HARD_MAX_BYTES) {
                log.warn("图片超过硬上限，跳过该图: imageId={}, size={}", imageId, bytes.length);
                continue;
            }
            String dataUrl = "data:" + doc.getContentType() + ";base64,"
                    + Base64.getEncoder().encodeToString(bytes);
            Map<String, Object> imageUrl = new LinkedHashMap<>();
            imageUrl.put("url", dataUrl);
            Map<String, Object> part = new LinkedHashMap<>();
            part.put("type", "image_url");
            part.put("image_url", imageUrl);
            parts.add(part);
        }
        return parts;
    }

    @Override
    public List<ChatMessage> decorate(List<ChatMessage> messages, List<String> imageIds, Long userId) {
        if (messages == null || messages.isEmpty() || imageIds == null || imageIds.isEmpty()) {
            return messages;
        }
        List<Map<String, Object>> parts = contentParts(imageIds, userId);
        if (parts.isEmpty()) {
            // 功能关闭等场景已在 contentParts 里记过 warning，这里保持原样退化为纯文本
            return messages;
        }
        int index = lastUserIndex(messages);
        if (index < 0) {
            log.warn("messages 里没有 user 消息，imageIds 已忽略: count={}", imageIds.size());
            return messages;
        }
        List<ChatMessage> result = new ArrayList<>(messages);
        ChatMessage original = result.get(index);
        String text = original.text() == null ? "" : original.text();
        result.set(index, ChatMessage.userWithImages(text + IMAGE_ONLY_REFERENCE_HINT, parts));
        return result;
    }

    private int lastUserIndex(List<ChatMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage message = messages.get(i);
            if (message != null && "user".equals(message.getRole())) {
                return i;
            }
        }
        return -1;
    }

    private byte[] readGridFs(String gridFsId) {
        ObjectId id = toObjectId(gridFsId);
        if (id == null) {
            return null;
        }
        try {
            GridFSFile file = gridFsTemplate.findOne(Query.query(Criteria.where("_id").is(id)));
            if (file == null) {
                return null;
            }
            GridFsResource resource = gridFsTemplate.getResource(file);
            if (!resource.exists()) {
                return null;
            }
            try (InputStream in = resource.getInputStream()) {
                return in.readAllBytes();
            }
        } catch (IOException | RuntimeException e) {
            log.warn("读取 AI 参考图失败: gridFsId={}, error={}", gridFsId, e.getMessage());
            return null;
        }
    }

    private ObjectId toObjectId(String value) {
        if (value == null || value.isBlank() || !ObjectId.isValid(value)) {
            return null;
        }
        return new ObjectId(value);
    }

    private String safeFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "image";
        }
        // 去掉路径分隔符与控制字符：文件名会进 GridFS metadata，也可能出现在日志里
        String cleaned = filename.replaceAll("[\\p{Cntrl}\"/\\\\]", "_").trim();
        if (cleaned.isBlank()) {
            return "image";
        }
        return cleaned.length() > MAX_NAME_LENGTH
                ? cleaned.substring(cleaned.length() - MAX_NAME_LENGTH)
                : cleaned;
    }
}
