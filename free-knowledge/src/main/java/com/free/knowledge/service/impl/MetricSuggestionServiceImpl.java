package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.knowledge.convert.MetricSuggestionConverter;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.mapper.RqMetricSuggestionMapper;
import com.free.knowledge.model.dto.MetricCreateDTO;
import com.free.knowledge.model.dto.MetricSuggestionBatchCreateDTO;
import com.free.knowledge.model.dto.MetricSuggestionBatchDeleteDTO;
import com.free.knowledge.model.dto.MetricSuggestionCreateDTO;
import com.free.knowledge.model.dto.MetricSuggestionListDTO;
import com.free.knowledge.model.dto.MetricSuggestionRebuildDTO;
import com.free.knowledge.model.dto.DocLinkDTO;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqMetricSuggestion;
import com.free.knowledge.model.vo.DocMetricLinkVO;
import com.free.knowledge.model.vo.MetricSuggestionVO;
import com.free.knowledge.service.DocLinkService;
import com.free.knowledge.service.MetricService;
import com.free.knowledge.service.MetricSuggestionService;
import com.free.knowledge.service.support.KnowledgeConstants;
import com.free.knowledge.service.support.MetricCandidateExtractor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class MetricSuggestionServiceImpl implements MetricSuggestionService {

    private static final int MAX_PAGE_SIZE = 100;

    private final RqMetricSuggestionMapper suggestionMapper;
    private final RqDocumentMapper documentMapper;
    private final MetricCandidateExtractor extractor;
    private final MetricSuggestionConverter converter;
    private final MetricService metricService;
    private final DocLinkService docLinkService;

    @Override
    public PageResult<MetricSuggestionVO> list(MetricSuggestionListDTO dto) {
        int pageNo = dto.getPage() == null || dto.getPage() < 1 ? 1 : dto.getPage();
        int pageSize = dto.getPageSize() == null
                ? 20 : Math.min(Math.max(dto.getPageSize(), 1), MAX_PAGE_SIZE);
        String status = normalizeStatus(dto.getStatus(),
                KnowledgeConstants.METRIC_SUGGESTION_PENDING);
        String keyword = dto.getKeyword() == null ? null : dto.getKeyword().trim();

        LambdaQueryWrapper<RqMetricSuggestion> wrapper = new LambdaQueryWrapper<RqMetricSuggestion>()
                .eq(RqMetricSuggestion::getStatus, status)
                .eq(dto.getDocumentId() != null, RqMetricSuggestion::getDocumentId, dto.getDocumentId())
                .like(StringUtils.hasText(keyword), RqMetricSuggestion::getName, keyword)
                .orderByDesc(RqMetricSuggestion::getConfidence)
                .orderByDesc(RqMetricSuggestion::getId);
        Page<RqMetricSuggestion> page = suggestionMapper.selectPage(
                new Page<>(pageNo, pageSize), wrapper);
        List<MetricSuggestionVO> list = toVOs(page.getRecords());
        return PageResult.of(list, page.getTotal());
    }

    @Override
    @Transactional
    public MetricSuggestionVO create(MetricSuggestionCreateDTO dto, Long userId, String username) {
        return createOne(dto, userId, username);
    }

    private MetricSuggestionVO createOne(MetricSuggestionCreateDTO dto, Long userId, String username) {
        RqMetricSuggestion suggestion = require(dto.getId());
        if (KnowledgeConstants.METRIC_SUGGESTION_CREATED.equals(suggestion.getStatus())
                && suggestion.getMetricId() != null) {
            return toVOs(List.of(suggestion)).get(0);
        }
        if (!KnowledgeConstants.METRIC_SUGGESTION_PENDING.equals(suggestion.getStatus())) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "该候选已忽略，不能创建指标");
        }

        MetricCreateDTO create = new MetricCreateDTO();
        create.setCode(defaultCode(dto.getCode(), suggestion.getId()));
        create.setName(defaultText(dto.getName(), suggestion.getName()));
        create.setUnit(defaultText(dto.getUnit(), suggestion.getUnitHint()));
        create.setDefinition(defaultText(dto.getDefinition(), suggestion.getDefinitionSnippet()));
        create.setCalcMode(dto.getCalcMode());
        create.setGranularity(dto.getGranularity());
        create.setDimensions(dto.getDimensions());
        // 默认 draft：口径 / 单位需要人工复核后再启用，避免污染 AI 规划
        create.setStatus("draft");

        var metric = metricService.create(create, userId, username);

        suggestion.setStatus(KnowledgeConstants.METRIC_SUGGESTION_CREATED);
        suggestion.setMetricId(metric.getId());
        suggestionMapper.updateById(suggestion);
        // 由本文档的候选创建，天然说明「文档 ↔ 指标」有关系：自动建立并确认关联
        autoLink(suggestion.getDocumentId(), metric.getId(), suggestion.getChunkId());
        log.info("由待建候选创建指标: suggestionId={}, metricId={}, code={}",
                suggestion.getId(), metric.getId(), metric.getCode());
        return toVOs(List.of(suggestion)).get(0);
    }

    @Override
    public BatchCreateResult batchCreate(MetricSuggestionBatchCreateDTO dto, Long userId, String username) {
        List<Long> ids = dto.getIds() == null ? List.of()
                : dto.getIds().stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .limit(50)
                .toList();
        if (ids.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "ids 不能为空");
        }
        List<MetricSuggestionService.Created> created = new ArrayList<>();
        List<MetricSuggestionService.Skipped> skipped = new ArrayList<>();
        List<MetricSuggestionService.Failed> failed = new ArrayList<>();
        for (Long id : ids) {
            try {
                RqMetricSuggestion suggestion = require(id);
                if (KnowledgeConstants.METRIC_SUGGESTION_CREATED.equals(suggestion.getStatus())
                        && suggestion.getMetricId() != null) {
                    skipped.add(new MetricSuggestionService.Skipped(
                            id, suggestion.getMetricId(), "已创建"));
                    continue;
                }
                if (!KnowledgeConstants.METRIC_SUGGESTION_PENDING.equals(suggestion.getStatus())) {
                    failed.add(new MetricSuggestionService.Failed(id, "该候选已忽略"));
                    continue;
                }
                MetricSuggestionCreateDTO single = new MetricSuggestionCreateDTO();
                single.setId(id);
                MetricSuggestionVO vo = createOne(single, userId, username);
                created.add(new MetricSuggestionService.Created(
                        id, vo.getMetricId(), defaultCode(null, id), vo.getName()));
            } catch (RuntimeException e) {
                failed.add(new MetricSuggestionService.Failed(id, e.getMessage()));
            }
        }
        log.info("批量创建待建指标: requested={}, created={}, skipped={}, failed={}",
                ids.size(), created.size(), skipped.size(), failed.size());
        return new BatchCreateResult(created, skipped, failed);
    }

    /** 创建指标后自动建立文档关联；已有关联则直接确认，失败只告警 */
    private void autoLink(Long documentId, Long metricId, Long chunkId) {
        try {
            List<DocMetricLinkVO> existing = docLinkService.listMetricLinks(documentId, metricId);
            if (!existing.isEmpty()) {
                DocLinkDTO confirm = new DocLinkDTO();
                confirm.setId(existing.get(0).getId());
                docLinkService.updateMetricStatus(confirm, KnowledgeConstants.LINK_STATUS_CONFIRMED);
                return;
            }
            DocLinkDTO bind = new DocLinkDTO();
            bind.setDocumentId(documentId);
            bind.setMetricId(metricId);
            bind.setRelationType(KnowledgeConstants.METRIC_RELATION_DEFINES);
            bind.setEvidenceChunkId(chunkId);
            bind.setSource(KnowledgeConstants.LINK_SOURCE_AUTO);
            docLinkService.bindMetric(bind);
        } catch (RuntimeException e) {
            log.warn("由候选创建指标后自动关联文档失败: documentId={}, metricId={}, error={}",
                    documentId, metricId, e.getMessage());
        }
    }

    @Override
    @Transactional
    public MetricSuggestionVO ignore(Long id) {
        RqMetricSuggestion suggestion = require(id);
        if (KnowledgeConstants.METRIC_SUGGESTION_CREATED.equals(suggestion.getStatus())) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "已创建的候选不能忽略");
        }
        if (!KnowledgeConstants.METRIC_SUGGESTION_IGNORED.equals(suggestion.getStatus())) {
            suggestion.setStatus(KnowledgeConstants.METRIC_SUGGESTION_IGNORED);
            suggestionMapper.updateById(suggestion);
        }
        return toVOs(List.of(suggestion)).get(0);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        RqMetricSuggestion suggestion = require(id);
        if (KnowledgeConstants.METRIC_SUGGESTION_CREATED.equals(suggestion.getStatus())) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "已创建指标的候选不能移除，请到指标管理处理");
        }
        suggestionMapper.deleteById(id);
    }

    @Override
    public BatchDeleteResult batchDelete(MetricSuggestionBatchDeleteDTO dto) {
        List<Long> ids = dto.getIds() == null ? List.of()
                : dto.getIds().stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .limit(100)
                .toList();
        if (ids.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "ids 不能为空");
        }
        int deleted = 0;
        List<Long> skipped = new ArrayList<>();
        List<MetricSuggestionService.Failed> failed = new ArrayList<>();
        for (Long id : ids) {
            try {
                RqMetricSuggestion suggestion = require(id);
                if (KnowledgeConstants.METRIC_SUGGESTION_CREATED.equals(suggestion.getStatus())) {
                    skipped.add(id);
                    continue;
                }
                suggestionMapper.deleteById(id);
                deleted++;
            } catch (RuntimeException e) {
                failed.add(new MetricSuggestionService.Failed(id, e.getMessage()));
            }
        }
        log.info("批量移除待建指标: requested={}, deleted={}, skipped={}, failed={}",
                ids.size(), deleted, skipped.size(), failed.size());
        return new BatchDeleteResult(deleted, skipped, failed);
    }

    @Override
    @Transactional
    public SuggestionResult rebuild(MetricSuggestionRebuildDTO dto, Long userId, String username) {
        RqDocument document = documentMapper.selectById(dto.getDocumentId());
        if (document == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "文档不存在: " + dto.getDocumentId());
        }
        int version = dto.getVersion() != null ? dto.getVersion() : document.getCurrentVersion();
        if (version <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "文档尚未入库，无法抽取指标候选");
        }
        return suggest(document.getId(), version);
    }

    @Override
    @Transactional
    public SuggestionResult suggest(Long documentId, Integer version) {
        List<MetricCandidateExtractor.Candidate> candidates = extractor.extract(documentId, version);
        if (candidates.isEmpty()) {
            return new SuggestionResult(0, 0, 0, 0);
        }
        Map<String, RqMetricSuggestion> existing = suggestionMapper.selectList(
                        new LambdaQueryWrapper<RqMetricSuggestion>()
                                .eq(RqMetricSuggestion::getDocumentId, documentId))
                .stream()
                .collect(Collectors.toMap(RqMetricSuggestion::getNormalizedName,
                        Function.identity(), (a, b) -> a));

        int created = 0;
        int updated = 0;
        int skipped = 0;
        // 用户主动移除过的候选不再自动生成（同文档同名抑制）
        Set<String> suppressed = new HashSet<>(suggestionMapper.selectDeletedNames(documentId));
        for (MetricCandidateExtractor.Candidate candidate : candidates) {
            if (suppressed.contains(candidate.normalizedName())) {
                skipped++;
                continue;
            }
            RqMetricSuggestion current = existing.get(candidate.normalizedName());
            if (current == null) {
                suggestionMapper.insert(newSuggestion(documentId, version, candidate));
                created++;
                continue;
            }
            if (!KnowledgeConstants.METRIC_SUGGESTION_PENDING.equals(current.getStatus())) {
                // 已创建 / 已忽略：尊重人工结论
                skipped++;
                continue;
            }
            current.setConfidence(max(current.getConfidence(), candidate.confidence()));
            current.setFrequency(candidate.frequency());
            current.setDefinitionSnippet(candidate.snippet());
            current.setUnitHint(candidate.unitHint());
            current.setChunkId(candidate.chunkId());
            current.setDocVersion(version);
            suggestionMapper.updateById(current);
            updated++;
        }
        log.info("待建指标候选抽取完成: documentId={}, version={}, extracted={}, created={}, updated={}, skipped={}",
                documentId, version, candidates.size(), created, updated, skipped);
        return new SuggestionResult(candidates.size(), created, updated, skipped);
    }

    private RqMetricSuggestion newSuggestion(Long documentId, Integer version,
                                             MetricCandidateExtractor.Candidate candidate) {
        RqMetricSuggestion suggestion = new RqMetricSuggestion();
        suggestion.setDocumentId(documentId);
        suggestion.setDocVersion(version);
        suggestion.setChunkId(candidate.chunkId());
        suggestion.setName(candidate.name());
        suggestion.setNormalizedName(candidate.normalizedName());
        suggestion.setUnitHint(candidate.unitHint());
        suggestion.setDefinitionSnippet(candidate.snippet());
        suggestion.setConfidence(candidate.confidence());
        suggestion.setFrequency(candidate.frequency());
        suggestion.setStatus(KnowledgeConstants.METRIC_SUGGESTION_PENDING);
        suggestion.setSource("auto");
        return suggestion;
    }

    private RqMetricSuggestion require(Long id) {
        if (id == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "id 不能为空");
        }
        RqMetricSuggestion suggestion = suggestionMapper.selectById(id);
        if (suggestion == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "待建指标候选不存在: " + id);
        }
        return suggestion;
    }

    private List<MetricSuggestionVO> toVOs(List<RqMetricSuggestion> entities) {
        if (entities.isEmpty()) {
            return List.of();
        }
        Map<Long, String> titles = new HashMap<>();
        List<Long> documentIds = entities.stream()
                .map(RqMetricSuggestion::getDocumentId).distinct().toList();
        documentMapper.selectBatchIds(documentIds).forEach(document ->
                titles.put(document.getId(), document.getTitle()));
        List<MetricSuggestionVO> result = new ArrayList<>(entities.size());
        for (RqMetricSuggestion entity : entities) {
            MetricSuggestionVO vo = converter.toVO(entity);
            vo.setDocumentTitle(titles.get(entity.getDocumentId()));
            result.add(vo);
        }
        return result;
    }

    private String normalizeStatus(String value, String defaultValue) {
        if (!StringUtils.hasText(value)) {
            return defaultValue;
        }
        String status = value.trim().toLowerCase(Locale.ROOT);
        if (!KnowledgeConstants.METRIC_SUGGESTION_STATUSES.contains(status)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "status 不支持: " + value + "，可选值 "
                            + KnowledgeConstants.METRIC_SUGGESTION_STATUSES);
        }
        return status;
    }

    private String defaultCode(String code, Long suggestionId) {
        if (StringUtils.hasText(code)) {
            return code.trim();
        }
        return "M" + suggestionId;
    }

    private String defaultText(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : fallback;
    }

    private BigDecimal max(BigDecimal left, BigDecimal right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left.compareTo(right) >= 0 ? left : right;
    }
}
