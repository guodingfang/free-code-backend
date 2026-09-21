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

import java.util.Map;

@Service
@RequiredArgsConstructor
public class ComponentServiceImpl implements ComponentService {

    private final PgComponentMapper mapper;
    private final ComponentContentRepository contentRepository;

    @Override
    public PageResult<PgComponent> list(Integer page, Integer pageSize, String keyword, Long moduleId) {
        Page<PgComponent> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);
        LambdaQueryWrapper<PgComponent> wrapper = new LambdaQueryWrapper<PgComponent>()
                .like(keyword != null && !keyword.isEmpty(), PgComponent::getName, keyword)
                .eq(moduleId != null, PgComponent::getModuleId, moduleId)
                .orderByDesc(PgComponent::getUpdatedAt);
        Page<PgComponent> result = mapper.selectPage(pageParam, wrapper);
        return PageResult.of(result.getRecords(), result.getTotal());
    }

    @Override
    @Transactional
    public PgComponent create(ComponentCreateDTO dto) {
        PgComponent entity = new PgComponent();
        copyFromDTO(entity, dto);

        // 保存 content 到 Mongo
        if (dto.getContent() != null) {
            ComponentContentDoc doc = new ComponentContentDoc();
            doc.setContent(dto.getContent());
            contentRepository.save(doc);
            entity.setContentRef(doc.getId());
        }

        mapper.insert(entity);
        return entity;
    }

    @Override
    public PgComponent getById(Long id) {
        PgComponent entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "组件不存在");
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
                contentRepository.findById(entity.getContentRef()).ifPresent(doc -> {
                    doc.setContent(dto.getContent());
                    contentRepository.save(doc);
                });
            } else {
                ComponentContentDoc doc = new ComponentContentDoc();
                doc.setComponentId(String.valueOf(id));
                doc.setContent(dto.getContent());
                contentRepository.save(doc);
                entity.setContentRef(doc.getId());
            }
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
