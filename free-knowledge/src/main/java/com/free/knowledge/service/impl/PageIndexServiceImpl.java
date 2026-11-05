package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.PageMetaClient;
import com.free.knowledge.mapper.RqPageIndexMapper;
import com.free.knowledge.model.document.PageLogicDoc;
import com.free.knowledge.model.dto.PageIndexListDTO;
import com.free.knowledge.model.dto.PageIndexRebuildDTO;
import com.free.knowledge.model.entity.RqPageIndex;
import com.free.knowledge.model.vo.PageIndexRebuildResultVO;
import com.free.knowledge.model.vo.PageIndexVO;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.PageIndexService;
import com.free.knowledge.service.support.KnowledgeConstants;
import com.free.knowledge.service.support.PageSchemaExtractor;
import com.free.knowledge.util.HashUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class PageIndexServiceImpl implements PageIndexService {

    private final RqPageIndexMapper pageIndexMapper;
    private final MongoTemplate mongoTemplate;
    private final PageMetaClient pageMetaClient;
    private final PageSchemaExtractor pageSchemaExtractor;
    private final JobService jobService;

    @Override
    public PageResult<PageIndexVO> list(PageIndexListDTO dto) {
        int pageNo = dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = dto.getPageSize() != null ? Math.min(Math.max(dto.getPageSize(), 1), 100) : 10;
        String keyword = dto.getKeyword() == null ? null : dto.getKeyword().trim();

        LambdaQueryWrapper<RqPageIndex> wrapper = new LambdaQueryWrapper<RqPageIndex>()
                .eq(dto.getModuleId() != null, RqPageIndex::getModuleId, dto.getModuleId())
                .and(keyword != null && !keyword.isEmpty(), w -> w
                        .like(RqPageIndex::getPageName, keyword)
                        .or()
                        .like(RqPageIndex::getSummary, keyword))
                .orderByDesc(RqPageIndex::getLastIndexedAt);

        Page<RqPageIndex> result = pageIndexMapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
        List<PageIndexVO> list = result.getRecords().stream().map(this::toVO).toList();
        return PageResult.of(list, result.getTotal());
    }

    @Override
    public PageIndexVO detail(Long pageId) {
        return toVO(requireIndex(pageId));
    }

    @Override
    public PageIndexRebuildResultVO rebuild(PageIndexRebuildDTO dto, Long userId, String username) {
        Long pageId = dto.getPageId();
        if (pageId == null || pageId <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "pageId 必须为正整数");
        }
        long start = System.currentTimeMillis();

        Map<String, Object> schema = dto.getSchema();
        String fetchedPageName = null;
        Long fetchedModuleId = null;
        Integer fetchedVersion = null;
        if (schema == null || schema.isEmpty()) {
            PageMetaClient.FetchedPage fetched = pageMetaClient.fetchPublished(pageId, dto.getEnv());
            if (fetched == null) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "无法从 free-page 获取页面 schema（pageId=" + pageId + "，env="
                                + (dto.getEnv() == null || dto.getEnv().isBlank() ? "prod" : dto.getEnv())
                                + "），可改为在请求里直接传 schema");
            }
            schema = fetched.schema();
            fetchedPageName = fetched.pageName();
            fetchedModuleId = fetched.moduleId();
            fetchedVersion = fetched.version();
        }

        PageSchemaExtractor.Extracted extracted = pageSchemaExtractor.extract(schema);
        String pageName = firstNonBlank(dto.getPageName(), extracted.pageName(), fetchedPageName);
        Long moduleId = firstNonNull(dto.getModuleId(), extracted.moduleId(), fetchedModuleId);
        Integer version = firstNonNull(dto.getVersion(), extracted.version(), fetchedVersion);
        // 版本变化、抽取算法变化都要视为变更，因此一并计入 hash
        String schemaHash = HashUtils.sha256(extracted.schemaHash()
                + "|v=" + version + "|ex=" + PageSchemaExtractor.EXTRACTOR_VERSION);

        RqPageIndex existing = findByPageId(pageId);
        if (existing != null && schemaHash.equals(existing.getSchemaHash())
                && !Boolean.TRUE.equals(dto.getForce())) {
            return unchanged(existing);
        }

        Long jobId = jobService.begin(KnowledgeConstants.JOB_PAGE_INDEX, pageId,
                userId, username, moduleId, pageId);
        try {
            LocalDateTime now = LocalDateTime.now();
            String schemaRef = upsertLogic(pageId, version, schemaHash, extracted, now);

            if (existing == null) {
                existing = new RqPageIndex();
                existing.setPageId(pageId);
            }
            existing.setPageName(truncate(pageName == null ? "" : pageName, 200));
            existing.setModuleId(moduleId);
            existing.setPublishedVersion(version);
            existing.setSchemaRef(schemaRef);
            existing.setSchemaHash(schemaHash);
            existing.setSummary(extracted.summary());
            existing.setElementTypes(extracted.elementTypes());
            existing.setApiCodes(extracted.apiCodes());
            existing.setDictTypes(extracted.dictTypes());
            existing.setVariableCodes(extracted.variableCodes());
            existing.setDataSourceCodes(extracted.dataSourceCodes());
            existing.setComponentCount(extracted.componentCount());
            existing.setLastIndexedAt(now);
            if (existing.getId() == null) {
                pageIndexMapper.insert(existing);
            } else {
                pageIndexMapper.updateById(existing);
            }

            jobService.succeed(jobId, KnowledgeConstants.STAGE_INDEXED,
                    System.currentTimeMillis() - start);

            PageIndexRebuildResultVO vo = new PageIndexRebuildResultVO();
            vo.setPageId(pageId);
            vo.setVersion(version);
            vo.setSchemaHash(schemaHash);
            vo.setComponentCount(extracted.componentCount());
            vo.setSummary(extracted.summary());
            vo.setChanged(true);
            vo.setIndexedAt(now);
            return vo;
        } catch (RuntimeException e) {
            jobService.fail(jobId, "PAGE_INDEX_FAILED", errorMessage(e),
                    System.currentTimeMillis() - start);
            throw e;
        }
    }

    private String upsertLogic(Long pageId, Integer version, String schemaHash,
                               PageSchemaExtractor.Extracted extracted, LocalDateTime now) {
        Query query = new Query(Criteria.where("pageId").is(pageId)
                .and("version").is(version)
                .and("schemaHash").is(schemaHash));
        Update update = new Update()
                .set("summary", extracted.summary())
                .set("elements", extracted.elements())
                .set("apis", extracted.apis())
                .set("dicts", extracted.dicts())
                .set("variables", extracted.variables())
                .set("bindings", extracted.bindings())
                .set("events", extracted.events())
                .set("extractedAt", now);
        mongoTemplate.upsert(query, update, PageLogicDoc.class);
        PageLogicDoc document = mongoTemplate.findOne(query, PageLogicDoc.class);
        if (document == null) {
            // 极端情况下 upsert 后立即读不到（最终一致），退化为返回空 ref，不影响主索引
            log.warn("页面逻辑快照 upsert 后未查询到: pageId={}, version={}", pageId, version);
            return null;
        }
        return document.getId();
    }

    private PageIndexRebuildResultVO unchanged(RqPageIndex existing) {
        PageIndexRebuildResultVO vo = new PageIndexRebuildResultVO();
        vo.setPageId(existing.getPageId());
        vo.setVersion(existing.getPublishedVersion());
        vo.setSchemaHash(existing.getSchemaHash());
        vo.setComponentCount(existing.getComponentCount());
        vo.setSummary(existing.getSummary());
        vo.setChanged(false);
        vo.setIndexedAt(existing.getLastIndexedAt());
        return vo;
    }

    private RqPageIndex requireIndex(Long pageId) {
        if (pageId == null || pageId <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "pageId 必须为正整数");
        }
        RqPageIndex index = findByPageId(pageId);
        if (index == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面索引不存在: " + pageId);
        }
        return index;
    }

    private RqPageIndex findByPageId(Long pageId) {
        return pageIndexMapper.selectOne(new LambdaQueryWrapper<RqPageIndex>()
                .eq(RqPageIndex::getPageId, pageId));
    }

    private PageIndexVO toVO(RqPageIndex index) {
        PageIndexVO vo = new PageIndexVO();
        vo.setId(index.getId());
        vo.setPageId(index.getPageId());
        vo.setPageName(index.getPageName());
        vo.setModuleId(index.getModuleId());
        vo.setPublishedVersion(index.getPublishedVersion());
        vo.setSchemaHash(index.getSchemaHash());
        vo.setSummary(index.getSummary());
        vo.setElementTypes(index.getElementTypes() == null ? List.of() : index.getElementTypes());
        vo.setApiCodes(index.getApiCodes() == null ? List.of() : index.getApiCodes());
        vo.setDictTypes(index.getDictTypes() == null ? List.of() : index.getDictTypes());
        vo.setVariableCodes(index.getVariableCodes() == null ? List.of() : index.getVariableCodes());
        vo.setDataSourceCodes(index.getDataSourceCodes() == null ? List.of() : index.getDataSourceCodes());
        vo.setComponentCount(index.getComponentCount() == null ? 0 : index.getComponentCount());
        vo.setLastIndexedAt(index.getLastIndexedAt());
        return vo;
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private String firstNonBlank(String... values) {        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    @SafeVarargs
    private final <T> T firstNonNull(T... values) {
        for (T value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private String errorMessage(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
