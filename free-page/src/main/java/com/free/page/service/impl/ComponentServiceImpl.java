package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgComponentMapper;
import com.free.page.model.document.ComponentContentDoc;
import com.free.page.model.dto.ComponentCreateDTO;
import com.free.page.model.entity.PgComponent;
import com.free.page.repository.ComponentContentRepository;
import com.free.page.service.ComponentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ComponentServiceImpl implements ComponentService {

    private final PgComponentMapper mapper;
    private final ComponentContentRepository contentRepository;

    @Override
    public PageResult<PgComponent> list(Integer page, Integer pageSize, String keyword, Long moduleId,
                                        String status, Integer includeContent) {
        Page<PgComponent> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);
        Integer statusCode = resolveStatus(status);
        LambdaQueryWrapper<PgComponent> wrapper = new LambdaQueryWrapper<PgComponent>()
                .like(keyword != null && !keyword.isEmpty(), PgComponent::getName, keyword)
                .eq(moduleId != null, PgComponent::getModuleId, moduleId)
                .eq(statusCode != null, PgComponent::getStatus, statusCode)
                .orderByDesc(PgComponent::getUpdatedAt);
        Page<PgComponent> result = mapper.selectPage(pageParam, wrapper);
        if (includeContent != null && includeContent > 0) {
            fillContent(result.getRecords());
        }
        return PageResult.of(result.getRecords(), result.getTotal());
    }

    @Override
    @Transactional
    public PgComponent create(ComponentCreateDTO dto) {
        PgComponent entity = new PgComponent();
        copyFromDTO(entity, dto);
        mapper.insert(entity);

        // 保存 content 到 Mongo；componentId 依赖 MySQL 自增/雪花 ID，因此放在 insert 之后
        if (dto.getContent() != null) {
            ComponentContentDoc doc = new ComponentContentDoc();
            doc.setComponentId(String.valueOf(entity.getId()));
            doc.setContent(dto.getContent());
            contentRepository.save(doc);
            entity.setContentRef(doc.getId());
            entity.setContent(dto.getContent());
            mapper.updateById(entity);
        }
        return entity;
    }

    @Override
    public PgComponent getById(Long id) {
        PgComponent entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "组件不存在");
        fillContent(entity);
        return entity;
    }

    @Override
    @Transactional
    public PgComponent update(Long id, ComponentCreateDTO dto) {
        PgComponent entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "组件不存在");
        copyFromDTO(entity, dto);

        if (dto.getContent() != null) {
            if (entity.getContentRef() != null) {
                contentRepository.findById(entity.getContentRef()).ifPresentOrElse(doc -> {
                    doc.setComponentId(String.valueOf(id));
                    doc.setContent(dto.getContent());
                    contentRepository.save(doc);
                }, () -> {
                    ComponentContentDoc doc = new ComponentContentDoc();
                    doc.setComponentId(String.valueOf(id));
                    doc.setContent(dto.getContent());
                    contentRepository.save(doc);
                    entity.setContentRef(doc.getId());
                });
            } else {
                ComponentContentDoc doc = new ComponentContentDoc();
                doc.setComponentId(String.valueOf(id));
                doc.setContent(dto.getContent());
                contentRepository.save(doc);
                entity.setContentRef(doc.getId());
            }
            entity.setContent(dto.getContent());
        }

        mapper.updateById(entity);
        return entity;
    }

    @Override
    @Transactional
    public void delete(Long id) {
        PgComponent entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "组件不存在");
        mapper.deleteById(id);
        if (entity.getContentRef() != null) {
            contentRepository.deleteById(entity.getContentRef());
        }
    }

    private void fillContent(List<PgComponent> components) {
        if (components == null || components.isEmpty()) {
            return;
        }
        Set<String> refs = components.stream()
                .map(PgComponent::getContentRef)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (refs.isEmpty()) {
            return;
        }
        Map<String, Map<String, Object>> contentById = new HashMap<>();
        contentRepository.findAllById(refs).forEach(doc -> {
            if (doc.getId() != null && doc.getContent() != null) {
                contentById.put(doc.getId(), doc.getContent());
            }
        });
        components.forEach(component -> component.setContent(contentById.get(component.getContentRef())));
    }

    private void fillContent(PgComponent component) {
        if (component == null || component.getContentRef() == null) {
            return;
        }
        contentRepository.findById(component.getContentRef())
                .ifPresent(doc -> component.setContent(doc.getContent()));
    }

    /**
     * 前端使用 draft/published/offline/deprecated；数据库仍是 TINYINT。
     * 同时兼容直接传 0/1/2/3，避免前端在过渡期混用。
     */
    private Integer resolveStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String value = status.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "draft" -> 0;
            case "published" -> 1;
            case "offline" -> 2;
            case "deprecated" -> 3;
            case "0" -> 0;
            case "1" -> 1;
            case "2" -> 2;
            case "3" -> 3;
            default -> throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的组件状态: " + status);
        };
    }

    private void copyFromDTO(PgComponent entity, ComponentCreateDTO dto) {
        if (dto.getCode() != null) entity.setCode(dto.getCode());
        if (dto.getName() != null) entity.setName(dto.getName());
        if (dto.getModuleId() != null) entity.setModuleId(dto.getModuleId());
        if (dto.getDescription() != null) entity.setDescription(dto.getDescription());
        if (dto.getStatus() != null) entity.setStatus(dto.getStatus());
        if (dto.getVisibility() != null) entity.setVisibility(dto.getVisibility());
        if (dto.getVersion() != null) entity.setVersion(dto.getVersion());
        if (dto.getAuthor() != null) entity.setAuthor(dto.getAuthor());
    }
}
