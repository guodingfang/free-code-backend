package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.config.MaterialProperties;
import com.free.page.convert.MaterialConverter;
import com.free.page.mapper.PgMaterialMapper;
import com.free.page.model.dto.MaterialListDTO;
import com.free.page.model.dto.MaterialUpdateDTO;
import com.free.page.model.entity.PgMaterial;
import com.free.page.model.entity.PgMaterialSpace;
import com.free.page.model.vo.MaterialConfigVO;
import com.free.page.model.vo.MaterialTagVO;
import com.free.page.model.vo.MaterialVO;
import com.free.page.service.MaterialService;
import com.free.page.service.MaterialSpaceService;
import com.free.page.util.MaterialFormats;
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
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 页面物料库实现：
 * <ul>
 *   <li>元数据在 MySQL {@code pg_material}，支持分页/类型/空间/标签筛选与权限校验；</li>
 *   <li>二进制在 free_page Mongo GridFS，独立 bucket {@code page_materials}；</li>
 *   <li>对外 URL 用随机 {@code assetKey}（不是可枚举的自增/雪花 ID），页面/组件保存该 URL 即可；</li>
 *   <li>空间为一级容器（默认空间兜底），标签为多选横向检索维度。</li>
 * </ul>
 */
@Slf4j
@Service
public class MaterialServiceImpl implements MaterialService {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 200;
    private static final int MAX_NAME_LENGTH = 100;
    private static final int MAX_TAGS = 10;
    private static final int MAX_TAG_LENGTH = 20;

    private final PgMaterialMapper mapper;
    private final GridFsTemplate gridFsTemplate;
    private final MaterialProperties properties;
    private final MaterialConverter converter;
    private final MaterialSpaceService spaceService;

    public MaterialServiceImpl(PgMaterialMapper mapper,
                               @Qualifier("materialGridFsTemplate") GridFsTemplate gridFsTemplate,
                               MaterialProperties properties,
                               MaterialConverter converter,
                               MaterialSpaceService spaceService) {
        this.mapper = mapper;
        this.gridFsTemplate = gridFsTemplate;
        this.properties = properties;
        this.converter = converter;
        this.spaceService = spaceService;
    }

    @Override
    public PageResult<MaterialVO> list(MaterialListDTO dto) {
        int pageNo = dto.getPage() == null || dto.getPage() < 1 ? 1 : dto.getPage();
        int pageSize = dto.getPageSize() == null || dto.getPageSize() < 1
                ? DEFAULT_PAGE_SIZE : Math.min(dto.getPageSize(), MAX_PAGE_SIZE);
        String type = MaterialFormats.normalizeType(dto.getType());
        String keyword = dto.getKeyword() == null ? null : dto.getKeyword().trim();

        LambdaQueryWrapper<PgMaterial> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(PgMaterial::getName, keyword)
                    .or().like(PgMaterial::getFilename, keyword));
        }
        wrapper.eq(type != null, PgMaterial::getType, type)
                .eq(dto.getSpaceId() != null, PgMaterial::getSpaceId, dto.getSpaceId());
        if (dto.getModuleId() != null) {
            List<Long> moduleSpaceIds = spaceService.idsForModule(dto.getModuleId());
            if (moduleSpaceIds.isEmpty()) {
                return PageResult.of(List.of(), 0);
            }
            wrapper.in(PgMaterial::getSpaceId, moduleSpaceIds);
        }
        for (String tag : normalizeFilterTags(dto.getTags())) {
            wrapper.apply("JSON_CONTAINS(tags, JSON_QUOTE({0}))", tag);
        }
        wrapper.orderByDesc(PgMaterial::getCreatedAt);

        Page<PgMaterial> result = mapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
        Set<Long> spaceIds = new LinkedHashSet<>();
        for (PgMaterial item : result.getRecords()) {
            if (item.getSpaceId() != null) {
                spaceIds.add(item.getSpaceId());
            }
        }
        Map<Long, String> spaceNames = spaceService.nameMap(spaceIds);
        List<MaterialVO> list = result.getRecords().stream()
                .map(item -> toVO(item, spaceNames.get(item.getSpaceId())))
                .toList();
        return PageResult.of(list, result.getTotal());
    }

    @Override
    public MaterialVO detail(Long id) {
        PgMaterial entity = mapper.selectById(id);
        if (entity == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "物料不存在");
        }
        return toVO(entity, spaceNamesOf(entity));
    }

    @Override
    public MaterialVO upload(byte[] content, String originalFilename, String contentTypeHint,
                             String name, String type, Long spaceId, List<String> tags,
                             Long uploaderId, String uploaderName) {
        if (!properties.isEnabled()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "物料管理未启用（page.material.enabled=false）");
        }
        if (uploaderId == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "未登录，无法上传物料");
        }
        if (content == null || content.length == 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "文件内容为空");
        }
        if (properties.getMaxBytes() > 0 && content.length > properties.getMaxBytes()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "文件超过上限 " + humanSize(properties.getMaxBytes()));
        }

        String safeFilename = MaterialFormats.sanitizeFilename(originalFilename);
        MaterialFormats.Inspection inspection = MaterialFormats.inspect(
                type, content, safeFilename, contentTypeHint);
        if (inspection.width() != null && inspection.height() != null) {
            long pixels = (long) inspection.width() * inspection.height();
            if (properties.getMaxPixels() > 0 && pixels > properties.getMaxPixels()) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "图片像素数超过上限（" + pixels + " > " + properties.getMaxPixels() + "）");
            }
        }
        String displayName = normalizeName(name, MaterialFormats.defaultName(safeFilename));
        List<String> normalizedTags = normalizeTags(tags);

        PgMaterialSpace space;
        if (spaceId == null) {
            space = spaceService.ensureDefaultSpace();
            if (space == null) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR, "默认物料空间初始化失败");
            }
        } else {
            space = spaceService.requireActive(spaceId);
        }

        String sha256 = MaterialFormats.sha256Hex(content);

        Document metadata = new Document()
                .append("uploaderId", uploaderId)
                .append("uploaderName", uploaderName)
                .append("sha256", sha256);
        ObjectId gridFsId = gridFsTemplate.store(
                new ByteArrayInputStream(content), safeFilename, inspection.contentType(), metadata);

        PgMaterial entity = new PgMaterial();
        entity.setName(displayName);
        entity.setType(inspection.type());
        entity.setFilename(safeFilename);
        entity.setContentType(inspection.contentType());
        entity.setSize((long) content.length);
        entity.setWidth(inspection.width());
        entity.setHeight(inspection.height());
        entity.setSha256(sha256);
        entity.setGridFsId(gridFsId.toHexString());
        entity.setAssetKey(UUID.randomUUID().toString().replace("-", ""));
        entity.setUploaderId(uploaderId);
        entity.setUploaderName(uploaderName);
        entity.setSpaceId(space.getId());
        entity.setTags(normalizedTags);
        try {
            mapper.insert(entity);
        } catch (RuntimeException e) {
            // MySQL 写入失败时清理刚写入的 GridFS 文件，避免孤儿文件
            try {
                gridFsTemplate.delete(Query.query(Criteria.where("_id").is(gridFsId)));
            } catch (Exception cleanupError) {
                log.warn("物料入库失败后清理 GridFS 失败: gridFsId={}, error={}",
                        gridFsId.toHexString(), cleanupError.getMessage());
            }
            throw e;
        }
        return converter.toVO(entity, buildUrl(entity.getAssetKey()), space.getName());
    }

    @Override
    public MaterialVO update(MaterialUpdateDTO dto, Long userId, String username) {
        PgMaterial entity = mapper.selectById(dto.getId());
        if (entity == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "物料不存在");
        }
        assertCanManage(entity, userId, username);
        if (dto.getName() != null) {
            String trimmed = dto.getName().trim();
            if (trimmed.isEmpty()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "物料名称不能为空");
            }
            if (trimmed.length() > MAX_NAME_LENGTH) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "物料名称不能超过 100 个字符");
            }
            entity.setName(trimmed);
        }
        if (dto.getType() != null) {
            String type = MaterialFormats.normalizeType(dto.getType());
            if (!MaterialFormats.isContentTypeAllowedForType(type, entity.getContentType())) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "物料类型与文件内容不兼容: " + type);
            }
            entity.setType(type);
        }
        if (dto.getTags() != null) {
            entity.setTags(normalizeTags(dto.getTags()));
        }
        if (dto.getSpaceId() != null) {
            PgMaterialSpace space = spaceService.requireActive(dto.getSpaceId());
            entity.setSpaceId(space.getId());
        }
        mapper.updateById(entity);
        return toVO(entity, spaceNamesOf(entity));
    }

    @Override
    public void delete(Long id, Long userId, String username) {
        PgMaterial entity = mapper.selectById(id);
        if (entity == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "物料不存在");
        }
        assertCanManage(entity, userId, username);
        mapper.deleteById(id);
        // 二进制不删除：已发布页面里的资源 URL 仍需可访问；磁盘清理留给后续引用检查任务。
    }

    @Override
    public MaterialAsset loadAsset(String assetKey) {
        if (!StringUtils.hasText(assetKey)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "物料不存在");
        }
        PgMaterial entity = mapper.selectByAssetKeyIncludingDeleted(assetKey.trim());
        if (entity == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "物料不存在");
        }
        byte[] bytes = readGridFs(entity.getGridFsId());
        if (bytes == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "物料文件已丢失");
        }
        return new MaterialAsset(bytes, entity.getContentType(), entity.getFilename(), entity.getType());
    }

    @Override
    public MaterialConfigVO config() {
        return MaterialConfigVO.builder()
                .enabled(properties.isEnabled())
                .maxBytes(properties.getMaxBytes())
                .maxPixels(properties.getMaxPixels())
                .maxTags(MAX_TAGS)
                .maxTagLength(MAX_TAG_LENGTH)
                .types(List.of(
                        option(MaterialFormats.TYPE_IMAGE,
                                MaterialFormats.IMAGE_CONTENT_TYPES, MaterialFormats.IMAGE_EXTENSIONS),
                        option(MaterialFormats.TYPE_ICON,
                                MaterialFormats.ICON_CONTENT_TYPES, MaterialFormats.ICON_EXTENSIONS),
                        option(MaterialFormats.TYPE_JSON,
                                List.of(MaterialFormats.JSON_CONTENT_TYPE), List.of("json")),
                        option(MaterialFormats.TYPE_FILE,
                                List.of(MaterialFormats.FILE_CONTENT_TYPE), List.of("*"))))
                .build();
    }

    @Override
    public List<MaterialTagVO> tags(Long spaceId) {
        LambdaQueryWrapper<PgMaterial> wrapper = new LambdaQueryWrapper<PgMaterial>()
                .eq(spaceId != null, PgMaterial::getSpaceId, spaceId);
        List<PgMaterial> materials = mapper.selectList(wrapper);
        Map<String, Long> counts = new HashMap<>();
        for (PgMaterial material : materials) {
            if (material.getTags() == null) {
                continue;
            }
            for (String tag : material.getTags()) {
                if (StringUtils.hasText(tag)) {
                    counts.merge(tag, 1L, Long::sum);
                }
            }
        }
        return counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(entry -> MaterialTagVO.builder()
                        .tag(entry.getKey())
                        .count(entry.getValue())
                        .build())
                .toList();
    }

    private MaterialConfigVO.TypeOption option(String type, List<String> contentTypes,
                                               List<String> extensions) {
        return MaterialConfigVO.TypeOption.builder()
                .type(type)
                .contentTypes(contentTypes)
                .extensions(extensions)
                .build();
    }

    private void assertCanManage(PgMaterial entity, Long userId, String username) {
        if (userId != null && userId.equals(entity.getUploaderId())) {
            return;
        }
        if (StringUtils.hasText(username) && "admin".equalsIgnoreCase(username)) {
            return;
        }
        throw new BusinessException(ResultCode.NO_PERMISSION, "只能管理自己上传的物料");
    }

    private MaterialVO toVO(PgMaterial entity, String spaceName) {
        return converter.toVO(entity, buildUrl(entity.getAssetKey()), spaceName);
    }

    private String spaceNamesOf(PgMaterial entity) {
        if (entity.getSpaceId() == null) {
            return null;
        }
        return spaceService.nameMap(List.of(entity.getSpaceId())).get(entity.getSpaceId());
    }

    private String normalizeName(String name, String fallback) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty()) {
            value = fallback;
        }
        if (value.length() > MAX_NAME_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "物料名称不能超过 100 个字符");
        }
        return value;
    }

    /**
     * 标签规范化：去首尾空格、去前导 #、忽略空值、保序去重；单标签 ≤20 字符、最多 10 个。
     */
    private List<String> normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String raw : tags) {
            if (raw == null) {
                continue;
            }
            String value = raw.trim();
            while (value.startsWith("#")) {
                value = value.substring(1).trim();
            }
            if (value.isEmpty()) {
                continue;
            }
            if (value.length() > MAX_TAG_LENGTH) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "单个标签不能超过 " + MAX_TAG_LENGTH + " 个字符: " + value);
            }
            normalized.add(value);
        }
        if (normalized.size() > MAX_TAGS) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "标签最多 " + MAX_TAGS + " 个");
        }
        return new ArrayList<>(normalized);
    }

    /** 筛选标签只做轻量清洗（不因历史/异常标签长度拒绝查询）。 */
    private List<String> normalizeFilterTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String raw : tags) {
            if (raw == null) {
                continue;
            }
            String value = raw.trim();
            while (value.startsWith("#")) {
                value = value.substring(1).trim();
            }
            if (!value.isEmpty()) {
                normalized.add(value);
            }
        }
        return new ArrayList<>(normalized);
    }

    private String buildUrl(String assetKey) {
        String base = properties.getPublicBaseUrl() == null ? "" : properties.getPublicBaseUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/api/materials/asset?key=" + assetKey;
    }

    private byte[] readGridFs(String gridFsId) {
        if (!StringUtils.hasText(gridFsId)) {
            return null;
        }
        ObjectId objectId;
        try {
            objectId = new ObjectId(gridFsId);
        } catch (IllegalArgumentException e) {
            log.warn("物料 gridFsId 非法: {}", gridFsId);
            return null;
        }
        try {
            GridFSFile file = gridFsTemplate.findOne(
                    Query.query(Criteria.where("_id").is(objectId)));
            if (file == null) {
                return null;
            }
            GridFsResource resource = gridFsTemplate.getResource(file);
            try (InputStream in = resource.getInputStream()) {
                return in.readAllBytes();
            }
        } catch (Exception e) {
            log.warn("读取物料 GridFS 失败: gridFsId={}, error={}", gridFsId, e.getMessage());
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "读取物料文件失败");
        }
    }

    private String humanSize(long bytes) {
        if (bytes >= 1024 * 1024) {
            return (bytes / 1024 / 1024) + "MB";
        }
        if (bytes >= 1024) {
            return (bytes / 1024) + "KB";
        }
        return bytes + "B";
    }
}
