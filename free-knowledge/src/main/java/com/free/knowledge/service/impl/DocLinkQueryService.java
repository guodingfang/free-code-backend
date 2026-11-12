package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.page.DataSourceMetaClient;
import com.free.knowledge.client.page.MetaResolution;
import com.free.knowledge.mapper.RqDocMetricLinkMapper;
import com.free.knowledge.mapper.RqDocPageLinkMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.mapper.RqMetricDataSourceMapper;
import com.free.knowledge.mapper.RqMetricMapper;
import com.free.knowledge.model.dto.LinkListDTO;
import com.free.knowledge.model.entity.RqDocMetricLink;
import com.free.knowledge.model.entity.RqDocPageLink;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqMetric;
import com.free.knowledge.model.entity.RqMetricDataSource;
import com.free.knowledge.model.vo.LinkItemVO;
import com.free.knowledge.model.vo.LinkListResultVO;
import com.free.knowledge.service.support.KnowledgeConstants;
import com.free.knowledge.service.support.LinkPageResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 关联统一查询：文档 / 页面 / 指标 / 数据源 四类节点的双向查询。
 * <p>
 * 从 DocLinkServiceImpl 抽出；只负责查询与投影，不负责 bind/unbind。
 */
@Service
@RequiredArgsConstructor
public class DocLinkQueryService {

    private static final String LINK_TYPE_USES = "uses";
    private static final String STALE_MISSING = "missing";

    private final RqDocPageLinkMapper pageLinkMapper;
    private final RqDocMetricLinkMapper metricLinkMapper;
    private final RqMetricDataSourceMapper metricDataSourceMapper;
    private final RqDocumentMapper documentMapper;
    private final RqMetricMapper metricMapper;
    private final DataSourceMetaClient dataSourceMetaClient;
    private final LinkPageResolver pageResolver;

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

    private List<LinkItemVO> linksFromDocument(Long documentId, String targetType, String linkType) {
        Long id = requireId(documentId, "sourceId");
        RqDocument document = requireDocument(id);
        List<LinkItemVO> items = new ArrayList<>();

        if (targetType == null || KnowledgeConstants.NODE_PAGE.equals(targetType)) {
            Map<Long, LinkPageResolver.PageName> pageNames = new HashMap<>();
            List<RqDocPageLink> links = pageLinkMapper.selectList(
                    new LambdaQueryWrapper<RqDocPageLink>()
                            .eq(RqDocPageLink::getDocumentId, id)
                            .orderByDesc(RqDocPageLink::getCreatedAt));
            for (RqDocPageLink link : links) {
                if (linkType != null && !linkType.equals(link.getRelationType())) {
                    continue;
                }
                LinkPageResolver.PageName page = pageResolver.resolve(link.getPageId(), pageNames);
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
        LinkPageResolver.PageName page = pageResolver.resolve(id, new HashMap<>());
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
                String staleReason = pageResolver.staleReasonOf(resolved);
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
        String dataSourceStaleReason = pageResolver.staleReasonOf(resolved);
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
        Map<Long, RqMetric> result = new HashMap<>();
        for (RqMetric metric : metricMapper.selectBatchIds(ids)) {
            result.put(metric.getId(), metric);
        }
        return result;
    }

    private Map<Long, RqDocument> loadDocuments(List<Long> documentIds) {
        List<Long> ids = documentIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, RqDocument> result = new HashMap<>();
        for (RqDocument document : documentMapper.selectBatchIds(ids)) {
            result.put(document.getId(), document);
        }
        return result;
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

    private Long requireId(Long value, String field) {
        if (value == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, field + " 不能为空");
        }
        return value;
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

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
        throw new BusinessException(ResultCode.PARAM_ERROR, field + " 不支持: " + value);
    }
}
