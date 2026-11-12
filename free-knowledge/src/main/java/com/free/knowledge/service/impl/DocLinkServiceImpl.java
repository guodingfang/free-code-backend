package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.page.DataSourceMetaClient;
import com.free.knowledge.client.page.MetaResolution;
import com.free.knowledge.client.page.PageMetaClient;
import com.free.knowledge.convert.LinkConverter;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.mapper.RqDocMetricLinkMapper;
import com.free.knowledge.mapper.RqDocPageLinkMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.mapper.RqMetricDataSourceMapper;
import com.free.knowledge.mapper.RqMetricMapper;
import com.free.knowledge.model.dto.DocLinkDTO;
import com.free.knowledge.model.dto.LinkListDTO;
import com.free.knowledge.model.dto.MetricBatchLinkDTO;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.entity.RqDocMetricLink;
import com.free.knowledge.model.entity.RqDocPageLink;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqMetric;
import com.free.knowledge.model.entity.RqMetricDataSource;
import com.free.knowledge.model.vo.DocMetricLinkVO;
import com.free.knowledge.model.vo.DocPageLinkVO;
import com.free.knowledge.model.vo.LinkItemVO;
import com.free.knowledge.model.vo.LinkListResultVO;
import com.free.knowledge.service.DocLinkService;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocLinkServiceImpl implements DocLinkService {

    private static final BigDecimal MIN_CONFIDENCE = BigDecimal.ZERO;
    private static final BigDecimal MAX_CONFIDENCE = BigDecimal.ONE;
    /** 指标 ↔ 数据源关联没有业务 relationType，统一用 uses */
    private static final String LINK_TYPE_USES = "uses";
    /** 目标确认不存在（文档 / 指标已删，页面 / 数据源在 free-page 中查不到） */
    private static final String STALE_MISSING = "missing";
    /** 目标所在服务暂时不可达，目标是否存在未知 */
    private static final String STALE_UNREACHABLE = "unreachable";

    private final RqDocPageLinkMapper pageLinkMapper;
    private final RqDocMetricLinkMapper metricLinkMapper;
    private final RqMetricDataSourceMapper metricDataSourceMapper;
    private final RqDocumentMapper documentMapper;
    private final RqMetricMapper metricMapper;
    private final RqChunkMapper chunkMapper;
    private final PageMetaClient pageMetaClient;
    private final DataSourceMetaClient dataSourceMetaClient;
    private final LinkConverter linkConverter;

    @Override
    @Transactional
    public DocPageLinkVO bindPage(DocLinkDTO dto) {
        Long documentId = requireId(dto.getDocumentId(), "documentId");
        Long pageId = requireId(dto.getPageId(), "pageId");
        requireDocument(documentId);
        String relationType = normalizeEnum(relationTypeOf(dto),
                KnowledgeConstants.PAGE_RELATION_TYPES,
                KnowledgeConstants.PAGE_RELATION_IMPLEMENTS, "relationType");
        Integer docVersion = normalizeVersion(dto.getDocVersion(), "docVersion");
        Integer pageVersion = normalizeVersion(dto.getPageVersion(), "pageVersion");
        BigDecimal confidence = normalizeConfidence(dto.getConfidence());

        RqDocPageLink link = findPageLink(documentId, pageId, relationType);
        if (link == null) {
            link = new RqDocPageLink();
            link.setDocumentId(documentId);
            link.setPageId(pageId);
            link.setRelationType(relationType);
            link.setDocVersion(docVersion);
            link.setPageVersion(pageVersion);
            link.setConfidence(confidence);
            link.setSource(normalizeEnum(dto.getSource(), KnowledgeConstants.LINK_SOURCES,
                    KnowledgeConstants.LINK_SOURCE_MANUAL, "source"));
            try {
                pageLinkMapper.insert(link);
                return toVO(link);
            } catch (DuplicateKeyException e) {
                link = findPageLink(documentId, pageId, relationType);
                if (link == null) {
                    throw e;
                }
            }
        }
        link.setDocVersion(docVersion);
        link.setPageVersion(pageVersion);
        link.setConfidence(confidence);
        if (dto.getSource() != null && !dto.getSource().isBlank()) {
            link.setSource(normalizeEnum(dto.getSource(), KnowledgeConstants.LINK_SOURCES,
                    KnowledgeConstants.LINK_SOURCE_MANUAL, "source"));
        }
        pageLinkMapper.updateById(link);
        return toVO(link);
    }

    @Override
    @Transactional
    public void unbindPage(DocLinkDTO dto) {
        if (dto.getId() != null) {
            RqDocPageLink link = pageLinkMapper.selectById(dto.getId());
            if (link == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "文档页面关联不存在: " + dto.getId());
            }
            if (dto.getDocumentId() != null && !dto.getDocumentId().equals(link.getDocumentId())) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "documentId 与关联记录不一致");
            }
            pageLinkMapper.deleteById(link.getId());
            return;
        }
        Long documentId = requireId(dto.getDocumentId(), "documentId");
        Long pageId = requireId(dto.getPageId(), "pageId");
        String relationType = normalizeOptionalEnum(relationTypeOf(dto),
                KnowledgeConstants.PAGE_RELATION_TYPES, "relationType");
        // relationType 为空时删除该文档-页面的全部关联
        pageLinkMapper.delete(new LambdaQueryWrapper<RqDocPageLink>()
                .eq(RqDocPageLink::getDocumentId, documentId)
                .eq(RqDocPageLink::getPageId, pageId)
                .eq(relationType != null, RqDocPageLink::getRelationType, relationType));
    }

    @Override
    public List<DocPageLinkVO> listPageLinks(Long documentId, Long pageId) {
        if (documentId == null && pageId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "documentId 与 pageId 至少传一个");
        }
        if (documentId != null) {
            requireDocument(documentId);
        }
        Map<Long, PageName> pageNames = new HashMap<>();
        return pageLinkMapper.selectList(new LambdaQueryWrapper<RqDocPageLink>()
                        .eq(documentId != null, RqDocPageLink::getDocumentId, documentId)
                        .eq(pageId != null, RqDocPageLink::getPageId, pageId)
                        .orderByDesc(RqDocPageLink::getCreatedAt))
                .stream()
                .map(link -> toVO(link, resolvePageName(link.getPageId(), pageNames)))
                .toList();
    }

    @Override
    public List<DocPageLinkVO> listPageLinksByDocument(Long documentId) {
        if (documentId == null) {
            return List.of();
        }
        Map<Long, PageName> pageNames = new HashMap<>();
        return pageLinkMapper.selectList(new LambdaQueryWrapper<RqDocPageLink>()
                        .eq(RqDocPageLink::getDocumentId, documentId)
                        .orderByDesc(RqDocPageLink::getCreatedAt))
                .stream()
                .map(link -> toVO(link, resolvePageName(link.getPageId(), pageNames)))
                .toList();
    }

    @Override
    @Transactional
    public DocMetricLinkVO bindMetric(DocLinkDTO dto) {
        Long documentId = requireId(dto.getDocumentId(), "documentId");
        Long metricId = requireId(dto.getMetricId(), "metricId");
        requireDocument(documentId);
        requireMetric(metricId);
        String relationType = normalizeEnum(relationTypeOf(dto),
                KnowledgeConstants.METRIC_RELATION_TYPES,
                KnowledgeConstants.METRIC_RELATION_DEFINES, "relationType");
        Integer docVersion = normalizeVersion(dto.getDocVersion(), "docVersion");
        Long evidenceChunkId = normalizeEvidenceChunk(dto.getEvidenceChunkId(), documentId);

        RqDocMetricLink link = findMetricLink(documentId, metricId, relationType);
        if (link == null) {
            link = new RqDocMetricLink();
            link.setDocumentId(documentId);
            link.setMetricId(metricId);
            link.setRelationType(relationType);
            link.setDocVersion(docVersion);
            link.setEvidenceChunkId(evidenceChunkId);
            link.setConfidence(normalizeConfidence(dto.getConfidence()));
            link.setSource(normalizeEnum(dto.getSource(), KnowledgeConstants.LINK_SOURCES,
                    KnowledgeConstants.LINK_SOURCE_MANUAL, "source"));
            link.setStatus(KnowledgeConstants.LINK_STATUS_CONFIRMED);
            try {
                metricLinkMapper.insert(link);
                return toVO(link, metricMapper.selectById(metricId));
            } catch (DuplicateKeyException e) {
                link = findMetricLink(documentId, metricId, relationType);
                if (link == null) {
                    throw e;
                }
            }
        }
        link.setDocVersion(docVersion);
        link.setEvidenceChunkId(evidenceChunkId);
        if (dto.getConfidence() != null) {
            link.setConfidence(normalizeConfidence(dto.getConfidence()));
        }
        // 人工绑定意味着认可：自动发现的 suggested / rejected 一律转为 confirmed
        if (dto.getSource() != null && !dto.getSource().isBlank()) {
            link.setSource(normalizeEnum(dto.getSource(), KnowledgeConstants.LINK_SOURCES,
                    KnowledgeConstants.LINK_SOURCE_MANUAL, "source"));
        } else if (link.getSource() == null) {
            link.setSource(KnowledgeConstants.LINK_SOURCE_MANUAL);
        }
        link.setStatus(KnowledgeConstants.LINK_STATUS_CONFIRMED);
        metricLinkMapper.updateById(link);
        return toVO(link, metricMapper.selectById(metricId));
    }

    @Override
    @Transactional
    public BatchResult batchBindMetric(MetricBatchLinkDTO dto) {
        Long documentId = requireId(dto.getDocumentId(), "documentId");
        requireDocument(documentId);
        List<Long> metricIds = dto.getMetricIds() == null ? List.of()
                : dto.getMetricIds().stream()
                .filter(Objects::nonNull)
                .distinct()
                .limit(100)
                .toList();
        if (metricIds.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "metricIds 不能为空");
        }
        List<DocMetricLinkVO> bound = new ArrayList<>();
        List<Failure> failed = new ArrayList<>();
        for (Long metricId : metricIds) {
            DocLinkDTO single = new DocLinkDTO();
            single.setDocumentId(documentId);
            single.setMetricId(metricId);
            single.setRelationType(dto.getRelationType());
            single.setEvidenceChunkId(dto.getEvidenceChunkId());
            single.setSource(KnowledgeConstants.LINK_SOURCE_MANUAL);
            try {
                bound.add(bindMetric(single));
            } catch (BusinessException e) {
                failed.add(new Failure(metricId, e.getMessage()));
            }
        }
        return new BatchResult(bound, failed);
    }

    @Override
    @Transactional
    public DocMetricLinkVO updateMetricStatus(DocLinkDTO dto, String status) {
        if (!KnowledgeConstants.METRIC_LINK_STATUSES.contains(status)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的关联状态: " + status);
        }
        RqDocMetricLink link;
        if (dto.getId() != null) {
            link = metricLinkMapper.selectById(dto.getId());
            if (link == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "文档指标关联不存在: " + dto.getId());
            }
            if (dto.getDocumentId() != null && !dto.getDocumentId().equals(link.getDocumentId())) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "documentId 与关联记录不一致");
            }
        } else {
            Long documentId = requireId(dto.getDocumentId(), "documentId");
            Long metricId = requireId(dto.getMetricId(), "metricId");
            String relationType = normalizeEnum(relationTypeOf(dto),
                    KnowledgeConstants.METRIC_RELATION_TYPES,
                    KnowledgeConstants.METRIC_RELATION_DEFINES, "relationType");
            link = findMetricLink(documentId, metricId, relationType);
            if (link == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "文档指标关联不存在");
            }
        }
        link.setStatus(status);
        metricLinkMapper.updateById(link);
        return toVO(link, metricMapper.selectById(link.getMetricId()));
    }

    @Override
    @Transactional
    public void unbindMetric(DocLinkDTO dto) {
        if (dto.getId() != null) {
            RqDocMetricLink link = metricLinkMapper.selectById(dto.getId());
            if (link == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "文档指标关联不存在: " + dto.getId());
            }
            if (dto.getDocumentId() != null && !dto.getDocumentId().equals(link.getDocumentId())) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "documentId 与关联记录不一致");
            }
            metricLinkMapper.deleteById(link.getId());
            return;
        }
        Long documentId = requireId(dto.getDocumentId(), "documentId");
        Long metricId = requireId(dto.getMetricId(), "metricId");
        String relationType = normalizeOptionalEnum(relationTypeOf(dto),
                KnowledgeConstants.METRIC_RELATION_TYPES, "relationType");
        metricLinkMapper.delete(new LambdaQueryWrapper<RqDocMetricLink>()
                .eq(RqDocMetricLink::getDocumentId, documentId)
                .eq(RqDocMetricLink::getMetricId, metricId)
                .eq(relationType != null, RqDocMetricLink::getRelationType, relationType));
    }

    @Override
    public List<DocMetricLinkVO> listMetricLinks(Long documentId, Long metricId) {
        if (documentId == null && metricId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "documentId 与 metricId 至少传一个");
        }
        if (documentId != null) {
            requireDocument(documentId);
        }
        if (metricId != null) {
            requireMetric(metricId);
        }
        List<RqDocMetricLink> links = metricLinkMapper.selectList(
                new LambdaQueryWrapper<RqDocMetricLink>()
                        .eq(documentId != null, RqDocMetricLink::getDocumentId, documentId)
                        .eq(metricId != null, RqDocMetricLink::getMetricId, metricId)
                        .orderByDesc(RqDocMetricLink::getCreatedAt));
        return toMetricVOs(links);
    }

    @Override
    public List<DocMetricLinkVO> listMetricLinksByDocument(Long documentId) {
        if (documentId == null) {
            return List.of();
        }
        return toMetricVOs(metricLinkMapper.selectList(
                new LambdaQueryWrapper<RqDocMetricLink>()
                        .eq(RqDocMetricLink::getDocumentId, documentId)
                        .orderByDesc(RqDocMetricLink::getCreatedAt)));
    }

    @Override
    public LinkListResultVO listLinks(LinkListDTO dto) {
        String sourceType = normalizeNodeType(dto.getSourceType(), "sourceType");
        if (sourceType == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "sourceType 不能为空");
        }
        String targetType = normalizeNodeType(dto.getTargetType(), "targetType");
        String linkType = trimToNull(dto.getLinkType());
        List<LinkItemVO> items = switch (sourceType) {
            case KnowledgeConstants.NODE_DOCUMENT ->
                    linksFromDocument(dto.getSourceId(), targetType, linkType);
            case KnowledgeConstants.NODE_PAGE ->
                    linksFromPage(dto.getSourceId(), targetType, linkType);
            case KnowledgeConstants.NODE_METRIC ->
                    linksFromMetric(dto.getSourceId(), targetType, linkType);
            case KnowledgeConstants.NODE_DATA_SOURCE ->
                    linksFromDataSource(dto.getSourceId(), targetType, linkType);
            default -> List.of();
        };
        items.sort(Comparator.comparing(LinkItemVO::getCreatedAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        LinkListResultVO result = new LinkListResultVO();
        result.setList(items);
        return result;
    }

    @Override
    @Transactional
    public void deleteLink(Long id) {
        Long linkId = requireId(id, "id");
        if (pageLinkMapper.selectById(linkId) != null) {
            pageLinkMapper.deleteById(linkId);
            return;
        }
        if (metricLinkMapper.selectById(linkId) != null) {
            metricLinkMapper.deleteById(linkId);
            return;
        }
        if (metricDataSourceMapper.selectById(linkId) != null) {
            metricDataSourceMapper.deleteById(linkId);
            return;
        }
        throw new BusinessException(ResultCode.NOT_FOUND, "关联记录不存在: " + linkId);
    }

    private List<LinkItemVO> linksFromDocument(Long documentId, String targetType, String linkType) {
        Long id = requireId(documentId, "sourceId");
        RqDocument document = requireDocument(id);
        List<LinkItemVO> items = new ArrayList<>();

        if (targetType == null || KnowledgeConstants.NODE_PAGE.equals(targetType)) {
            Map<Long, PageName> pageNames = new HashMap<>();
            List<RqDocPageLink> links = pageLinkMapper.selectList(
                    new LambdaQueryWrapper<RqDocPageLink>()
                            .eq(RqDocPageLink::getDocumentId, id)
                            .orderByDesc(RqDocPageLink::getCreatedAt));
            for (RqDocPageLink link : links) {
                if (linkType != null && !linkType.equals(link.getRelationType())) {
                    continue;
                }
                PageName page = resolvePageName(link.getPageId(), pageNames);
                LinkItemVO item = item(link.getId(),
                        KnowledgeConstants.NODE_DOCUMENT, id, document.getTitle(),
                        KnowledgeConstants.NODE_PAGE, link.getPageId(), page.name(),
                        link.getRelationType());
                item.setStale(page.stale());
                item.setStaleReason(page.staleReason());
                item.setCreatedAt(link.getCreatedAt());
                items.add(item);
            }
        }

        if (targetType == null || KnowledgeConstants.NODE_METRIC.equals(targetType)) {
            List<RqDocMetricLink> links = metricLinkMapper.selectList(
                    new LambdaQueryWrapper<RqDocMetricLink>()
                            .eq(RqDocMetricLink::getDocumentId, id)
                            .orderByDesc(RqDocMetricLink::getCreatedAt));
            Map<Long, RqMetric> metrics = loadMetrics(links.stream()
                    .map(RqDocMetricLink::getMetricId).toList());
            for (RqDocMetricLink link : links) {
                if (linkType != null && !linkType.equals(link.getRelationType())) {
                    continue;
                }
                RqMetric metric = metrics.get(link.getMetricId());
                LinkItemVO item = item(link.getId(),
                        KnowledgeConstants.NODE_DOCUMENT, id, document.getTitle(),
                        KnowledgeConstants.NODE_METRIC, link.getMetricId(),
                        metric == null ? null : metric.getName(), link.getRelationType());
                item.setEvidenceChunkId(link.getEvidenceChunkId());
                item.setConfidence(link.getConfidence());
                item.setSource(link.getSource());
                item.setStatus(link.getStatus());
                item.setStale(metric == null);
                item.setStaleReason(metric == null ? STALE_MISSING : null);
                item.setCreatedAt(link.getCreatedAt());
                items.add(item);
            }
        }
        return items;
    }

    private List<LinkItemVO> linksFromPage(Long pageId, String targetType, String linkType) {
        Long id = requireId(pageId, "sourceId");
        if (targetType != null && !KnowledgeConstants.NODE_DOCUMENT.equals(targetType)) {
            return List.of();
        }
        PageName page = resolvePageName(id, new HashMap<>());
        List<RqDocPageLink> links = pageLinkMapper.selectList(new LambdaQueryWrapper<RqDocPageLink>()
                .eq(RqDocPageLink::getPageId, id)
                .orderByDesc(RqDocPageLink::getCreatedAt));
        Map<Long, RqDocument> documents = loadDocuments(links.stream()
                .map(RqDocPageLink::getDocumentId).toList());
        List<LinkItemVO> items = new ArrayList<>();
        for (RqDocPageLink link : links) {
            if (linkType != null && !linkType.equals(link.getRelationType())) {
                continue;
            }
            RqDocument document = documents.get(link.getDocumentId());
            LinkItemVO item = item(link.getId(),
                    KnowledgeConstants.NODE_PAGE, id, page.name(),
                    KnowledgeConstants.NODE_DOCUMENT, link.getDocumentId(),
                    document == null ? null : document.getTitle(), link.getRelationType());
            String staleReason = page.staleReason();
            if (staleReason == null && document == null) {
                staleReason = STALE_MISSING;
            }
            item.setStale(staleReason != null);
            item.setStaleReason(staleReason);
            item.setCreatedAt(link.getCreatedAt());
            items.add(item);
        }
        return items;
    }

    private List<LinkItemVO> linksFromMetric(Long metricId, String targetType, String linkType) {
        Long id = requireId(metricId, "sourceId");
        RqMetric metric = requireMetric(id);
        List<LinkItemVO> items = new ArrayList<>();

        if (targetType == null || KnowledgeConstants.NODE_DOCUMENT.equals(targetType)) {
            List<RqDocMetricLink> links = metricLinkMapper.selectList(
                    new LambdaQueryWrapper<RqDocMetricLink>()
                            .eq(RqDocMetricLink::getMetricId, id)
                            .orderByDesc(RqDocMetricLink::getCreatedAt));
            Map<Long, RqDocument> documents = loadDocuments(links.stream()
                    .map(RqDocMetricLink::getDocumentId).toList());
            for (RqDocMetricLink link : links) {
                if (linkType != null && !linkType.equals(link.getRelationType())) {
                    continue;
                }
                RqDocument document = documents.get(link.getDocumentId());
                LinkItemVO item = item(link.getId(),
                        KnowledgeConstants.NODE_METRIC, id, metric.getName(),
                        KnowledgeConstants.NODE_DOCUMENT, link.getDocumentId(),
                        document == null ? null : document.getTitle(), link.getRelationType());
                item.setEvidenceChunkId(link.getEvidenceChunkId());
                item.setConfidence(link.getConfidence());
                item.setSource(link.getSource());
                item.setStatus(link.getStatus());
                item.setStale(document == null);
                item.setStaleReason(document == null ? STALE_MISSING : null);
                item.setCreatedAt(link.getCreatedAt());
                items.add(item);
            }
        }

        if (targetType == null || KnowledgeConstants.NODE_DATA_SOURCE.equals(targetType)) {
            if (linkType != null && !LINK_TYPE_USES.equals(linkType)) {
                return items;
            }
            List<RqMetricDataSource> links = metricDataSourceMapper.selectList(
                    new LambdaQueryWrapper<RqMetricDataSource>()
                            .eq(RqMetricDataSource::getMetricId, id)
                            .orderByAsc(RqMetricDataSource::getPriority));
            Map<Long, MetaResolution<DataSourceMetaClient.FetchedDataSource>> cache = new HashMap<>();
            for (RqMetricDataSource link : links) {
                MetaResolution<DataSourceMetaClient.FetchedDataSource> resolved = cache.computeIfAbsent(
                        link.getDataSourceId(), dataSourceMetaClient::resolve);
                DataSourceMetaClient.FetchedDataSource dataSource = resolved.value();
                LinkItemVO item = item(link.getId(),
                        KnowledgeConstants.NODE_METRIC, id, metric.getName(),
                        KnowledgeConstants.NODE_DATA_SOURCE, link.getDataSourceId(),
                        dataSource == null ? null : dataSource.name(), LINK_TYPE_USES);
                item.setEnv(link.getEnv());
                item.setPriority(link.getPriority());
                item.setFieldMappings(link.getFieldMappings());
                String staleReason = staleReasonOf(resolved);
                item.setStale(staleReason != null);
                item.setStaleReason(staleReason);
                item.setCreatedAt(link.getCreatedAt());
                items.add(item);
            }
        }
        return items;
    }

    private List<LinkItemVO> linksFromDataSource(Long dataSourceId, String targetType, String linkType) {
        Long id = requireId(dataSourceId, "sourceId");
        if (targetType != null && !KnowledgeConstants.NODE_METRIC.equals(targetType)) {
            return List.of();
        }
        if (linkType != null && !LINK_TYPE_USES.equals(linkType)) {
            return List.of();
        }
        MetaResolution<DataSourceMetaClient.FetchedDataSource> resolved =
                dataSourceMetaClient.resolve(id);
        DataSourceMetaClient.FetchedDataSource dataSource = resolved.value();
        String dataSourceStaleReason = staleReasonOf(resolved);
        List<RqMetricDataSource> links = metricDataSourceMapper.selectList(
                new LambdaQueryWrapper<RqMetricDataSource>()
                        .eq(RqMetricDataSource::getDataSourceId, id)
                        .orderByAsc(RqMetricDataSource::getPriority));
        Map<Long, RqMetric> metrics = loadMetrics(links.stream()
                .map(RqMetricDataSource::getMetricId).toList());
        List<LinkItemVO> items = new ArrayList<>();
        for (RqMetricDataSource link : links) {
            RqMetric metric = metrics.get(link.getMetricId());
            LinkItemVO item = item(link.getId(),
                    KnowledgeConstants.NODE_DATA_SOURCE, id,
                    dataSource == null ? null : dataSource.name(),
                    KnowledgeConstants.NODE_METRIC, link.getMetricId(),
                    metric == null ? null : metric.getName(), LINK_TYPE_USES);
            item.setEnv(link.getEnv());
            item.setPriority(link.getPriority());
            item.setFieldMappings(link.getFieldMappings());
            String staleReason = metric == null ? STALE_MISSING : dataSourceStaleReason;
            item.setStale(staleReason != null);
            item.setStaleReason(staleReason);
            item.setCreatedAt(link.getCreatedAt());
            items.add(item);
        }
        return items;
    }

    private Map<Long, RqMetric> loadMetrics(List<Long> metricIds) {
        List<Long> ids = metricIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return metricMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(RqMetric::getId, Function.identity()));
    }

    private Map<Long, RqDocument> loadDocuments(List<Long> documentIds) {
        List<Long> ids = documentIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return documentMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(RqDocument::getId, Function.identity()));
    }

    private PageName resolvePageName(Long pageId, Map<Long, PageName> cache) {
        return cache.computeIfAbsent(pageId, key -> {
            MetaResolution<PageMetaClient.FetchedPage> resolved =
                    pageMetaClient.resolvePublished(key, "dev");
            if (resolved.ok()) {
                return new PageName(resolved.value().pageName(), null);
            }
            return new PageName(null, staleReasonOf(resolved));
        });
    }

    /**
     * 只有对方服务不可达时才标 unreachable；业务错误（1100 / 空 page）都视为目标已不存在。
     */
    private String staleReasonOf(MetaResolution<?> resolution) {
        if (resolution.ok()) {
            return null;
        }
        return resolution.status() == MetaResolution.Status.UNAVAILABLE
                ? STALE_UNREACHABLE : STALE_MISSING;
    }

    private LinkItemVO item(Long linkId, String sourceType, Long sourceId, String sourceName,
                            String targetType, Long targetId, String targetName, String linkType) {
        LinkItemVO item = new LinkItemVO();
        item.setId(linkId);
        item.setSourceType(sourceType);
        item.setSourceId(sourceId);
        item.setSourceName(sourceName);
        item.setTargetType(targetType);
        item.setTargetId(targetId);
        item.setTargetName(targetName);
        item.setLinkType(linkType);
        return item;
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 前端契约用 linkType，内部与旧调用方用 relationType；以 relationType 为准 */
    private String relationTypeOf(DocLinkDTO dto) {
        return dto.getRelationType() != null ? dto.getRelationType() : dto.getLinkType();
    }

    /** 节点类型大小写不敏感，dataSource / datasource 都接受，统一返回 dataSource */
    private String normalizeNodeType(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.equalsIgnoreCase(KnowledgeConstants.NODE_DOCUMENT)) {
            return KnowledgeConstants.NODE_DOCUMENT;
        }
        if (normalized.equalsIgnoreCase(KnowledgeConstants.NODE_PAGE)) {
            return KnowledgeConstants.NODE_PAGE;
        }
        if (normalized.equalsIgnoreCase(KnowledgeConstants.NODE_METRIC)) {
            return KnowledgeConstants.NODE_METRIC;
        }
        if (normalized.equalsIgnoreCase(KnowledgeConstants.NODE_DATA_SOURCE)
                || normalized.equalsIgnoreCase("datasource")) {
            return KnowledgeConstants.NODE_DATA_SOURCE;
        }
        throw new BusinessException(ResultCode.PARAM_ERROR,
                field + " 不支持: " + value + "，可选值 " + KnowledgeConstants.LINK_NODE_TYPES);
    }

    private record PageName(String name, String staleReason) {
        boolean stale() {
            return staleReason != null;
        }
    }

    private List<DocMetricLinkVO> toMetricVOs(List<RqDocMetricLink> links) {
        if (links.isEmpty()) {
            return List.of();
        }
        List<Long> metricIds = links.stream()
                .map(RqDocMetricLink::getMetricId)
                .distinct()
                .toList();
        Map<Long, RqMetric> metricMap = metricMapper.selectBatchIds(metricIds).stream()
                .collect(Collectors.toMap(RqMetric::getId, Function.identity()));
        return links.stream().map(link -> toVO(link, metricMap.get(link.getMetricId()))).toList();
    }

    private RqDocPageLink findPageLink(Long documentId, Long pageId, String relationType) {
        return pageLinkMapper.selectOne(new LambdaQueryWrapper<RqDocPageLink>()
                .eq(RqDocPageLink::getDocumentId, documentId)
                .eq(RqDocPageLink::getPageId, pageId)
                .eq(RqDocPageLink::getRelationType, relationType));
    }

    private RqDocMetricLink findMetricLink(Long documentId, Long metricId, String relationType) {
        return metricLinkMapper.selectOne(new LambdaQueryWrapper<RqDocMetricLink>()
                .eq(RqDocMetricLink::getDocumentId, documentId)
                .eq(RqDocMetricLink::getMetricId, metricId)
                .eq(RqDocMetricLink::getRelationType, relationType));
    }

    private RqDocument requireDocument(Long id) {
        RqDocument document = documentMapper.selectById(id);
        if (document == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "文档不存在: " + id);
        }
        return document;
    }

    private RqMetric requireMetric(Long id) {
        RqMetric metric = metricMapper.selectById(id);
        if (metric == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "指标不存在: " + id);
        }
        return metric;
    }

    private Long normalizeEvidenceChunk(Long chunkId, Long documentId) {
        if (chunkId == null) {
            return null;
        }
        RqChunk chunk = chunkMapper.selectById(chunkId);
        if (chunk == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "证据切块不存在: " + chunkId);
        }
        if (!documentId.equals(chunk.getDocumentId())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "证据切块不属于该文档");
        }
        return chunkId;
    }

    private Long requireId(Long value, String field) {
        if (value == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, field + " 不能为空");
        }
        return value;
    }

    private Integer normalizeVersion(Integer version, String field) {
        if (version == null) {
            return null;
        }
        if (version <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, field + " 必须为正整数");
        }
        return version;
    }

    private BigDecimal normalizeConfidence(BigDecimal confidence) {
        if (confidence == null) {
            return null;
        }
        if (confidence.compareTo(MIN_CONFIDENCE) < 0 || confidence.compareTo(MAX_CONFIDENCE) > 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "confidence 必须在 0–1 之间");
        }
        return confidence.setScale(4, RoundingMode.HALF_UP);
    }

    private String normalizeEnum(String value, Set<String> allowed, String defaultValue, String field) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    field + " 不支持: " + value + "，可选值 " + allowed);
        }
        return normalized;
    }

    private String normalizeOptionalEnum(String value, Set<String> allowed, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return normalizeEnum(value, allowed, null, field);
    }

    private DocPageLinkVO toVO(RqDocPageLink link) {
        return toVO(link, null);
    }

    private DocPageLinkVO toVO(RqDocPageLink link, PageName page) {
        DocPageLinkVO vo = linkConverter.toPageLinkVO(link);
        if (page != null) {
            vo.setPageName(page.name());
            vo.setStale(page.stale());
            vo.setStaleReason(page.staleReason());
        }
        return vo;
    }

    private DocMetricLinkVO toVO(RqDocMetricLink link, RqMetric metric) {
        DocMetricLinkVO vo = linkConverter.toMetricLinkVO(link);
        if (metric != null) {
            vo.setMetricCode(metric.getCode());
            vo.setMetricName(metric.getName());
        }
        return vo;
    }
}
