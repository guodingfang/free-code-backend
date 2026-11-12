package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.knowledge.mapper.RqMetricDataSourceMapper;
import com.free.knowledge.mapper.RqMetricMapper;
import com.free.knowledge.model.dto.MetricResolveDTO;
import com.free.knowledge.model.entity.RqMetric;
import com.free.knowledge.model.entity.RqMetricDataSource;
import com.free.knowledge.model.vo.MetricResolveVO;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 指标解析：按 code / 关键词 / moduleId 返回轻量指标定义。
 * <p>
 * 从 MetricServiceImpl 抽出，供 Plan / AI 语义注入复用；不负责指标 CRUD 与数据源绑定。
 */
@Service
@RequiredArgsConstructor
public class MetricResolveService {

    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Z0-9_-]{1,64}$");

    private final RqMetricMapper metricMapper;
    private final RqMetricDataSourceMapper metricDataSourceMapper;

    public List<MetricResolveVO> resolve(MetricResolveDTO dto) {
        int limit = dto == null || dto.getLimit() == null
                ? 10 : Math.min(Math.max(dto.getLimit(), 1), 50);
        List<String> codes = normalizeCodes(dto == null ? null : dto.getCodes());
        String query = dto == null ? null : trimToNull(dto.getQuery());
        Long moduleId = dto == null ? null : dto.getModuleId();

        LambdaQueryWrapper<RqMetric> wrapper = new LambdaQueryWrapper<RqMetric>()
                .eq(RqMetric::getStatus, KnowledgeConstants.METRIC_ACTIVE)
                .eq(moduleId != null, RqMetric::getModuleId, moduleId)
                .orderByDesc(RqMetric::getUpdatedAt)
                .last("LIMIT " + limit);
        if (!codes.isEmpty()) {
            wrapper.in(RqMetric::getCode, codes);
        } else if (query != null) {
            String keyword = query.length() > 100 ? query.substring(0, 100) : query;
            wrapper.and(w -> w.like(RqMetric::getName, keyword)
                    .or()
                    .like(RqMetric::getDefinition, keyword));
        }
        List<RqMetric> metrics = metricMapper.selectList(wrapper);
        if (metrics.isEmpty()) {
            return List.of();
        }
        Map<Long, List<String>> dataSourceCodes = loadDataSourceCodes(
                metrics.stream().map(RqMetric::getId).toList());
        List<MetricResolveVO> result = new ArrayList<>(metrics.size());
        for (RqMetric metric : metrics) {
            result.add(toVO(metric, dataSourceCodes.getOrDefault(metric.getId(), List.of())));
        }
        return result;
    }

    private MetricResolveVO toVO(RqMetric metric, List<String> dataSourceCodes) {
        MetricResolveVO vo = new MetricResolveVO();
        vo.setId(metric.getId());
        vo.setCode(metric.getCode());
        vo.setName(metric.getName());
        String definition = metric.getDefinition();
        if (definition != null && definition.length() > 300) {
            definition = definition.substring(0, 300) + "…";
        }
        vo.setDefinition(definition);
        vo.setUnit(metric.getUnit());
        vo.setCalcMode(metric.getCalcMode());
        vo.setGranularity(metric.getGranularity());
        vo.setDimensions(metric.getDimensions() == null ? List.of() : metric.getDimensions());
        vo.setDataSourceCodes(dataSourceCodes);
        return vo;
    }

    private List<String> normalizeCodes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : codes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String code = raw.trim().toUpperCase(Locale.ROOT);
            if (!CODE_PATTERN.matcher(code).matches()) {
                continue;
            }
            result.add(code);
            if (result.size() >= 20) {
                break;
            }
        }
        return new ArrayList<>(result);
    }

    private Map<Long, List<String>> loadDataSourceCodes(List<Long> metricIds) {
        if (metricIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<String>> result = new HashMap<>();
        List<RqMetricDataSource> links = metricDataSourceMapper.selectList(
                new LambdaQueryWrapper<RqMetricDataSource>()
                        .in(RqMetricDataSource::getMetricId, metricIds)
                        .eq(RqMetricDataSource::getStatus, 1)
                        .orderByAsc(RqMetricDataSource::getPriority));
        for (RqMetricDataSource link : links) {
            String code = trimToNull(link.getDataSourceCode());
            if (code == null && link.getDataSourceId() != null) {
                code = String.valueOf(link.getDataSourceId());
            }
            if (code != null) {
                result.computeIfAbsent(link.getMetricId(), key -> new ArrayList<>()).add(code);
            }
        }
        return result;
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
