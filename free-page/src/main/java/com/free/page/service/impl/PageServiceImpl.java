package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgPageMapper;
import com.free.page.mapper.PgPageVersionMapper;
import com.free.page.model.document.PageSchemaDoc;
import com.free.page.model.document.PageSchemaVersionDoc;
import com.free.page.model.document.TemplateSchemaDoc;
import com.free.page.model.dto.PageCreateDTO;
import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgPageVersion;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.PageVersionVO;
import com.free.page.repository.PageSchemaRepository;
import com.free.page.repository.PageSchemaVersionRepository;
import com.free.page.repository.TemplateSchemaRepository;
import com.free.page.service.PageService;
import com.free.page.service.TemplateService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PageServiceImpl implements PageService {

    private final PgPageMapper pageMapper;
    private final PgPageVersionMapper pageVersionMapper;
    private final PageSchemaRepository schemaRepository;
    private final PageSchemaVersionRepository schemaVersionRepository;
    private final TemplateSchemaRepository templateSchemaRepository;
    private final MongoTemplate mongoTemplate;

    @Override
    public PageResult<PageMetaVO> list(Integer page, Integer pageSize, String keyword, String status, Boolean deleted) {
        Page<PgPage> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);

        LambdaQueryWrapper<PgPage> wrapper = new LambdaQueryWrapper<PgPage>()
                .like(StringUtils.hasText(keyword), PgPage::getName, keyword)
                .eq(StringUtils.hasText(status), PgPage::getStatus, status)
                .orderByDesc(PgPage::getUpdatedAt);

        if (Boolean.TRUE.equals(deleted)) {
            // 查回收站：deleted = 1
            wrapper.eq(PgPage::getDeleted, 1);
        }
        // 默认 MyBatis-Plus @TableLogic 会过滤 deleted = 0

        Page<PgPage> result = pageMapper.selectPage(pageParam, wrapper);
        List<PageMetaVO> voList = result.getRecords().stream().map(this::toMetaVO).collect(Collectors.toList());
        return PageResult.of(voList, result.getTotal());
    }

    @Override
    @Transactional
    public PageMetaVO create(PageCreateDTO dto) {
        PgPage page = new PgPage();
        page.setName(dto.getName());
        page.setDescription(dto.getDescription());
        page.setAuthor(dto.getAuthor());
        page.setStatus("draft");
        page.setVersion(1);
        pageMapper.insert(page);

        // 创建空 schema 到 Mongo
        PageSchemaDoc schema = new PageSchemaDoc();
        schema.setPageId(String.valueOf(page.getId()));
        schema.setPageName(page.getName());
        schema.setElements(new ArrayList<>());
        schema.setElementsMap(new HashMap<>());
        schema.setConfig(new HashMap<>());
        schema.setApis(new HashMap<>());
        schema.setEvents(new ArrayList<>());
        schema.setVariables(new ArrayList<>());
        schema.setVersion(1);
        schema.setUpdatedAt(LocalDateTime.now());
        schemaRepository.save(schema);

        return toMetaVO(page);
    }

    @Override
    public Map<String, Object> getSchema(Long id) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));
        if (schema == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面 Schema 不存在");
        }
        // 返回完整 schema 作为 Map
        Map<String, Object> result = new HashMap<>();
        result.put("pageId", schema.getPageId());
        result.put("pageName", schema.getPageName());
        result.put("moduleId", schema.getModuleId());
        result.put("config", schema.getConfig());
        result.put("events", schema.getEvents());
        result.put("apis", schema.getApis());
        result.put("variables", schema.getVariables());
        result.put("elements", schema.getElements());
        result.put("elementsMap", schema.getElementsMap());
        result.put("version", schema.getVersion());
        return result;
    }

    @Override
    @Transactional
    public PageMetaVO saveSchema(Long id, Map<String, Object> schemaData, String operator) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        // 更新 Mongo schema
        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));
        if (schema == null) {
            schema = new PageSchemaDoc();
            schema.setPageId(String.valueOf(id));
        }
        if (schemaData.containsKey("config")) schema.setConfig((Map<String, Object>) schemaData.get("config"));
        if (schemaData.containsKey("events")) schema.setEvents((List<Map<String, Object>>) schemaData.get("events"));
        if (schemaData.containsKey("apis")) schema.setApis((Map<String, Object>) schemaData.get("apis"));
        if (schemaData.containsKey("variables")) schema.setVariables((List<Map<String, Object>>) schemaData.get("variables"));
        if (schemaData.containsKey("elements")) schema.setElements((List<Map<String, Object>>) schemaData.get("elements"));
        if (schemaData.containsKey("elementsMap")) schema.setElementsMap((Map<String, Object>) schemaData.get("elementsMap"));
        if (schemaData.containsKey("pageName")) schema.setPageName((String) schemaData.get("pageName"));
        schema.setUpdatedAt(LocalDateTime.now());
        schemaRepository.save(schema);

        // 同步更新 MySQL meta
        if (schemaData.containsKey("pageName")) {
            page.setName((String) schemaData.get("pageName"));
        }
        pageMapper.updateById(page);

        return toMetaVO(page);
    }

    @Override
    public void delete(Long id) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        pageMapper.deleteById(id); // 逻辑删除
    }

    @Override
    @Transactional
    public PageMetaVO publish(Long id, String operator) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        // 递增版本
        int newVersion = (page.getVersion() != null ? page.getVersion() : 0) + 1;
        page.setVersion(newVersion);
        page.setStatus("published");
        pageMapper.updateById(page);

        // 深拷贝当前 schema 到版本快照
        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));
        if (schema != null) {
            PageSchemaVersionDoc versionDoc = new PageSchemaVersionDoc();
            versionDoc.setPageId(String.valueOf(id));
            versionDoc.setVersion(newVersion);
            versionDoc.setSchema(cloneSchema(schema));
            versionDoc.setOperator(operator);
            versionDoc.setCreatedAt(LocalDateTime.now());
            schemaVersionRepository.save(versionDoc);

            // 写入 MySQL 版本记录
            PgPageVersion pageVersion = new PgPageVersion();
            pageVersion.setPageId(id);
            pageVersion.setVersion(newVersion);
            pageVersion.setOperator(operator);
            pageVersion.setSchemaRef(versionDoc.getId());
            pageVersionMapper.insert(pageVersion);

            // 更新工作副本版本号
            schema.setVersion(newVersion);
            schemaRepository.save(schema);
        }

        return toMetaVO(page);
    }

    @Override
    public PageMetaVO offline(Long id) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        page.setStatus("offline");
        pageMapper.updateById(page);
        return toMetaVO(page);
    }

    @Override
    public PageMetaVO restore(Long id) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        // 恢复：手动清 deleted
        page.setDeleted(0);
        pageMapper.updateById(page);
        return toMetaVO(page);
    }

    @Override
    @Transactional
    public Map<String, Object> rollback(Long id, Integer version) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        // 从版本快照恢复
        List<PageSchemaVersionDoc> versions = schemaVersionRepository.findByPageIdOrderByVersionDesc(String.valueOf(id));
        PageSchemaVersionDoc target = versions.stream()
                .filter(v -> version.equals(v.getVersion()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "版本快照不存在"));

        // 覆写工作副本
        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));
        if (schema == null) {
            schema = new PageSchemaDoc();
            schema.setPageId(String.valueOf(id));
        }
        Map<String, Object> snapshot = target.getSchema();
        schema.setConfig((Map<String, Object>) snapshot.getOrDefault("config", new HashMap<>()));
        schema.setEvents((List<Map<String, Object>>) snapshot.getOrDefault("events", new ArrayList<>()));
        schema.setApis((Map<String, Object>) snapshot.getOrDefault("apis", new HashMap<>()));
        schema.setVariables((List<Map<String, Object>>) snapshot.getOrDefault("variables", new ArrayList<>()));
        schema.setElements((List<Map<String, Object>>) snapshot.getOrDefault("elements", new ArrayList<>()));
        schema.setElementsMap((Map<String, Object>) snapshot.getOrDefault("elementsMap", new HashMap<>()));
        schema.setUpdatedAt(LocalDateTime.now());
        schemaRepository.save(schema);

        return getSchema(id);
    }

    @Override
    @Transactional
    public PageMetaVO copy(Long id, String name, String author) {
        PgPage source = pageMapper.selectById(id);
        if (source == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        // 复制 meta
        PgPage newPage = new PgPage();
        newPage.setName(name != null ? name : source.getName() + " - 副本");
        newPage.setDescription(source.getDescription());
        newPage.setAuthor(author);
        newPage.setStatus("draft");
        newPage.setVersion(1);
        newPage.setModuleId(source.getModuleId());
        pageMapper.insert(newPage);

        // 复制 schema
        PageSchemaDoc sourceSchema = schemaRepository.findByPageId(String.valueOf(id));
        if (sourceSchema != null) {
            PageSchemaDoc newSchema = new PageSchemaDoc();
            newSchema.setPageId(String.valueOf(newPage.getId()));
            newSchema.setPageName(newPage.getName());
            newSchema.setModuleId(sourceSchema.getModuleId());
            newSchema.setConfig(cloneMap(sourceSchema.getConfig()));
            newSchema.setEvents(cloneList(sourceSchema.getEvents()));
            newSchema.setApis(cloneMap(sourceSchema.getApis()));
            newSchema.setVariables(cloneList(sourceSchema.getVariables()));
            newSchema.setElements(cloneList(sourceSchema.getElements()));
            newSchema.setElementsMap(cloneMap(sourceSchema.getElementsMap()));
            newSchema.setVersion(1);
            newSchema.setUpdatedAt(LocalDateTime.now());
            schemaRepository.save(newSchema);
        }

        return toMetaVO(newPage);
    }

    @Override
    @Transactional
    public Map<String, Object> saveAsTemplate(Long id, String name, String description, String author) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));

        // 保存模板 schema 到 Mongo
        TemplateSchemaDoc templateSchema = new TemplateSchemaDoc();
        templateSchema.setTemplateId(String.valueOf(id));
        templateSchema.setSchema(schema != null ? cloneSchema(schema) : new HashMap<>());
        templateSchemaRepository.save(templateSchema);

        Map<String, Object> result = new HashMap<>();
        result.put("templateId", templateSchema.getId());
        result.put("name", name);
        result.put("description", description);
        result.put("author", author);
        result.put("schemaRef", templateSchema.getId());
        return result;
    }

    @Override
    public PageMetaVO setModule(Long id, Long moduleId) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        page.setModuleId(moduleId);
        pageMapper.updateById(page);
        return toMetaVO(page);
    }

    @Override
    public List<PageVersionVO> versions(Long id) {
        List<PgPageVersion> versions = pageVersionMapper.selectList(
                new LambdaQueryWrapper<PgPageVersion>()
                        .eq(PgPageVersion::getPageId, id)
                        .orderByDesc(PgPageVersion::getVersion)
        );
        return versions.stream().map(v -> PageVersionVO.builder()
                .id(String.valueOf(v.getId()))
                .pageId(String.valueOf(v.getPageId()))
                .version(v.getVersion())
                .operator(v.getOperator())
                .remark(v.getRemark())
                .createdAt(v.getCreatedAt())
                .build()
        ).collect(Collectors.toList());
    }

    private PageMetaVO toMetaVO(PgPage page) {
        return PageMetaVO.builder()
                .id(String.valueOf(page.getId()))
                .name(page.getName())
                .description(page.getDescription())
                .status(page.getStatus())
                .version(page.getVersion())
                .author(page.getAuthor())
                .previewImg(page.getPreviewImg())
                .moduleId(page.getModuleId() != null ? String.valueOf(page.getModuleId()) : null)
                .deleted(page.getDeleted())
                .createdAt(page.getCreatedAt())
                .updatedAt(page.getUpdatedAt())
                .build();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> cloneSchema(PageSchemaDoc schema) {
        Map<String, Object> clone = new HashMap<>();
        clone.put("config", cloneMap(schema.getConfig()));
        clone.put("events", cloneList(schema.getEvents()));
        clone.put("apis", cloneMap(schema.getApis()));
        clone.put("variables", cloneList(schema.getVariables()));
        clone.put("elements", cloneList(schema.getElements()));
        clone.put("elementsMap", cloneMap(schema.getElementsMap()));
        return clone;
    }

    private Map<String, Object> cloneMap(Map<String, Object> source) {
        return source != null ? new HashMap<>(source) : new HashMap<>();
    }

    private List<Map<String, Object>> cloneList(List<Map<String, Object>> source) {
        return source != null ? new ArrayList<>(source) : new ArrayList<>();
    }
}
