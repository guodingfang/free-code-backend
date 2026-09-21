package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgPageMapper;
import com.free.page.mapper.PgTemplateMapper;
import com.free.page.model.document.TemplateSchemaDoc;
import com.free.page.model.dto.PageCreateDTO;
import com.free.page.model.dto.TemplateCreateDTO;
import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgTemplate;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.TemplateVO;
import com.free.page.repository.TemplateSchemaRepository;
import com.free.page.service.PageService;
import com.free.page.service.TemplateService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class TemplateServiceImpl implements TemplateService {

    private final PgTemplateMapper templateMapper;
    private final TemplateSchemaRepository templateSchemaRepository;
    private final PgPageMapper pageMapper;
    private final PageService pageService;

    @Override
    public PageResult<TemplateVO> list(Integer page, Integer pageSize, String keyword) {
        Page<PgTemplate> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);
        LambdaQueryWrapper<PgTemplate> wrapper = new LambdaQueryWrapper<PgTemplate>()
                .like(StringUtils.hasText(keyword), PgTemplate::getName, keyword)
                .orderByDesc(PgTemplate::getUpdatedAt);

        Page<PgTemplate> result = templateMapper.selectPage(pageParam, wrapper);
        List<TemplateVO> voList = result.getRecords().stream().map(this::toVO).collect(Collectors.toList());
        return PageResult.of(voList, result.getTotal());
    }

    @Override
    @Transactional
    public TemplateVO create(TemplateCreateDTO dto) {
        // 保存 schema 到 Mongo
        TemplateSchemaDoc schemaDoc = new TemplateSchemaDoc();
        schemaDoc.setSchema(dto.getSchema() != null ? dto.getSchema() : Map.of());
        templateSchemaRepository.save(schemaDoc);

        PgTemplate template = new PgTemplate();
        template.setName(dto.getName());
        template.setDescription(dto.getDescription());
        template.setPreviewImg(dto.getPreviewImg());
        template.setAuthor(dto.getAuthor());
        template.setSchemaRef(schemaDoc.getId());
        templateMapper.insert(template);

        return toVO(template);
    }

    @Override
    public TemplateVO getById(Long id) {
        PgTemplate template = templateMapper.selectById(id);
        if (template == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模板不存在");
        }
        return toVO(template);
    }

    @Override
    @Transactional
    public TemplateVO update(Long id, TemplateCreateDTO dto) {
        PgTemplate template = templateMapper.selectById(id);
        if (template == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模板不存在");
        }
        if (dto.getName() != null) template.setName(dto.getName());
        if (dto.getDescription() != null) template.setDescription(dto.getDescription());
        if (dto.getPreviewImg() != null) template.setPreviewImg(dto.getPreviewImg());
        if (dto.getAuthor() != null) template.setAuthor(dto.getAuthor());
        templateMapper.updateById(template);

        // 更新 schema
        if (dto.getSchema() != null && template.getSchemaRef() != null) {
            templateSchemaRepository.findById(template.getSchemaRef()).ifPresent(doc -> {
                doc.setSchema(dto.getSchema());
                templateSchemaRepository.save(doc);
            });
        }

        return toVO(template);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        PgTemplate template = templateMapper.selectById(id);
        if (template == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模板不存在");
        }
        templateMapper.deleteById(id);
        // 清理 Mongo schema
        if (template.getSchemaRef() != null) {
            templateSchemaRepository.deleteById(template.getSchemaRef());
        }
    }

    @Override
    @Transactional
    public PageMetaVO createPage(Long id, String name, String author) {
        PgTemplate template = templateMapper.selectById(id);
        if (template == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模板不存在");
        }

        // 从模板创建页面
        PageCreateDTO dto = new PageCreateDTO();
        dto.setName(name);
        dto.setAuthor(author);
        PageMetaVO page = pageService.create(dto);

        // 将模板 schema 复制到页面
        if (template.getSchemaRef() != null) {
            templateSchemaRepository.findById(template.getSchemaRef()).ifPresent(doc -> {
                pageService.saveSchema(Long.valueOf(page.getId()), doc.getSchema(), author);
            });
        }

        return page;
    }

    private TemplateVO toVO(PgTemplate template) {
        Map<String, Object> schema = null;
        if (template.getSchemaRef() != null) {
            schema = templateSchemaRepository.findById(template.getSchemaRef())
                    .map(TemplateSchemaDoc::getSchema)
                    .orElse(null);
        }
        return TemplateVO.builder()
                .id(String.valueOf(template.getId()))
                .name(template.getName())
                .description(template.getDescription())
                .previewImg(template.getPreviewImg())
                .author(template.getAuthor())
                .schema(schema)
                .createdAt(template.getCreatedAt())
                .updatedAt(template.getUpdatedAt())
                .build();
    }
}
