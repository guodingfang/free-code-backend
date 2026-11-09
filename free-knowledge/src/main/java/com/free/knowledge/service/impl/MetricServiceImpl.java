package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.page.DataSourceMetaClient;
import com.free.knowledge.client.page.MetaResolution;
import com.free.knowledge.convert.MetricConverter;
import com.free.knowledge.mapper.RqMetricDataSourceMapper;
import com.free.knowledge.mapper.RqMetricMapper;
import com.free.knowledge.model.dto.FieldMappingDTO;
import com.free.knowledge.model.dto.MetricCreateDTO;
import com.free.knowledge.model.dto.MetricDataSourceLinkDTO;
import com.free.knowledge.model.dto.MetricListDTO;
import com.free.knowledge.model.dto.MetricResolveDTO;
import com.free.knowledge.model.dto.MetricUpdateDTO;
import com.free.knowledge.model.entity.RqMetric;
import com.free.knowledge.model.entity.RqMetricDataSource;
import com.free.knowledge.model.vo.MetricDataSourceVO;
import com.free.knowledge.model.vo.MetricDetailVO;
import com.free.knowledge.model.vo.MetricResolveVO;
import com.free.knowledge.model.vo.MetricVO;
import com.free.knowledge.service.MetricService;
import com.free.knowledge.service.support.KnowledgeConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class MetricServiceImpl implements MetricService {

    private static final int MAX_NAME_CHARS = 200;
    private static final int MAX_DEFINITION_CHARS = 5_000;
    private static final int MAX_UNIT_CHARS = 32;
    private static final int MAX_FORMULA_CHARS = 5_000;
    private static final int MAX_DIMENSIONS = 20;
    private static final int MAX_DIMENSION_CHARS = 50;
    private static final int MAX_MAPPING_ENTRIES = 100;
    private static final int MAX_MAPPING_KEY_CHARS = 100;
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Z0-9_-]{1,64}$");
    private static final String STALE_MISSING = "missing";
    private static final String STALE_UNREACHABLE = "unreachable";

    private final RqMetricMapper metricMapper;
    private final RqMetricDataSourceMapper metricDataSourceMapper;
    private final DataSourceMetaClient dataSourceMetaClient;
    private final MetricConverter metricConverter;

    @Override
    public PageResult<MetricVO> list(MetricListDTO dto) {
        int pageNo = dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = dto.getPageSize() != null ? Math.min(Math.max(dto.getPageSize(), 1), 100) : 10;
        String status = normalizeOptionalEnum(dto.getStatus(),
                KnowledgeConstants.METRIC_STATUSES, "status");
        String calcMode = normalizeOptionalEnum(dto.getCalcMode(),
                KnowledgeConstants.METRIC_CALC_MODES, "calcMode");

        LambdaQueryWrapper<RqMetric> wrapper = new LambdaQueryWrapper<>();
        if (dto.getKeyword() != null && !dto.getKeyword().isBlank()) {
            String keyword = dto.getKeyword().trim();
            wrapper.and(w -> w.like(RqMetric::getCode, keyword)
                    .or()
                    .like(RqMetric::getName, keyword));
        }
        wrapper.eq(dto.getModuleId() != null, RqMetric::getModuleId, dto.getModuleId())
                .eq(status != null, RqMetric::getStatus, status)
                .eq(calcMode != null, RqMetric::getCalcMode, calcMode)
                .orderByDesc(RqMetric::getUpdatedAt);

        Page<RqMetric> result = metricMapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
        List<MetricVO> list = result.getRecords().stream().map(metricConverter::toVO).toList();
        return PageResult.of(list, result.getTotal());
    }

    @Override
    @Transactional
    public MetricVO create(MetricCreateDTO dto, Long userId, String username) {
        String code = normalizeCode(dto.getCode());
        if (existsCode(code, null)) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "指标编码已存在: " + code);
        }
        RqMetric metric = new RqMetric();
        metric.setCode(code);
        apply(metric, dto, true);
        metric.setOwnerId(userId);
        metric.setOwnerName(username);
        try {
            metricMapper.insert(metric);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "指标编码已存在: " + code);
        }
        return metricConverter.toVO(metric);
    }

    @Override
    @Transactional
    public MetricVO update(MetricUpdateDTO dto) {
        RqMetric metric = requireMetric(dto.getId());
        String code = normalizeCode(dto.getCode());
        if (!code.equals(metric.getCode())) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "指标编码创建后不可修改: " + metric.getCode());
        }
        apply(metric, dto, false);
        metricMapper.updateById(metric);
        return metricConverter.toVO(metric);
    }

    @Override
    public MetricDetailVO detail(Long id) {
        RqMetric metric = requireMetric(id);
        MetricDetailVO vo = metricConverter.toDetailVO(metric);
        vo.setDataSources(listDataSourcesInternal(id));
        return vo;
    }

    @Override
    @Transactional
    public void delete(Long id) {
        requireMetric(id);
        // 绑定是派生关系，随指标一起软删；M4 的文档↔指标关联不在这里级联
        metricDataSourceMapper.delete(new LambdaQueryWrapper<RqMetricDataSource>()
                .eq(RqMetricDataSource::getMetricId, id));
        metricMapper.deleteById(id);
    }

    @Override
    @Transactional
    public MetricDataSourceVO bindDataSource(MetricDataSourceLinkDTO dto) {
        if (dto.getMetricId() == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "metricId 不能为空");
        }
        if (dto.getDataSourceId() == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "dataSourceId 不能为空");
        }
        requireMetric(dto.getMetricId());
        String env = normalizeEnum(dto.getEnv(), KnowledgeConstants.ENVS,
                KnowledgeConstants.ENV_PROD, "env");
        Map<String, Object> fieldMapping = normalizeFieldMapping(dto.getFieldMapping());
        List<FieldMappingDTO> fieldMappings = normalizeFieldMappings(dto.getFieldMappings());
        int priority = dto.getPriority() == null ? 0 : dto.getPriority();
        int status = normalizeStatus(dto.getStatus());

        RqMetricDataSource link = findLink(dto.getMetricId(), dto.getDataSourceId(), env);
        if (link == null) {
            link = new RqMetricDataSource();
            link.setMetricId(dto.getMetricId());
            link.setDataSourceId(dto.getDataSourceId());
            link.setEnv(env);
            link.setDataSourceCode(trimToNull(dto.getDataSourceCode()));
            link.setFieldMapping(fieldMapping);
            link.setFieldMappings(fieldMappings);
            link.setPriority(priority);
            link.setStatus(status);
            try {
                metricDataSourceMapper.insert(link);
                return toEnrichedVO(link);
            } catch (DuplicateKeyException e) {
                // 并发绑定：回查后转为更新
                link = findLink(dto.getMetricId(), dto.getDataSourceId(), env);
                if (link == null) {
                    throw e;
                }
            }
        }
        if (dto.getDataSourceCode() != null) {
            link.setDataSourceCode(trimToNull(dto.getDataSourceCode()));
        }
        link.setFieldMapping(fieldMapping);
        link.setFieldMappings(fieldMappings);
        link.setPriority(priority);
        link.setStatus(status);
        metricDataSourceMapper.updateById(link);
        return toEnrichedVO(link);
    }

    @Override
    @Transactional
    public void unbindDataSource(MetricDataSourceLinkDTO dto) {
        if (dto.getId() != null) {
            RqMetricDataSource link = metricDataSourceMapper.selectById(dto.getId());
            if (link == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "指标数据源绑定不存在: " + dto.getId());
            }
            if (dto.getMetricId() != null && !dto.getMetricId().equals(link.getMetricId())) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "metricId 与绑定记录不一致");
            }
            metricDataSourceMapper.deleteById(link.getId());
            return;
        }
        if (dto.getMetricId() == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "metricId 不能为空");
        }
        if (dto.getDataSourceId() == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "dataSourceId 不能为空");
        }
        String env = normalizeEnum(dto.getEnv(), KnowledgeConstants.ENVS,
                KnowledgeConstants.ENV_PROD, "env");
        // 幂等：不存在也返回成功
        metricDataSourceMapper.delete(new LambdaQueryWrapper<RqMetricDataSource>()
                .eq(RqMetricDataSource::getMetricId, dto.getMetricId())
                .eq(RqMetricDataSource::getDataSourceId, dto.getDataSourceId())
                .eq(RqMetricDataSource::getEnv, env));
    }

    @Override
    public List<MetricDataSourceVO> listDataSources(Long metricId) {
        requireMetric(metricId);
        return listDataSourcesInternal(metricId);
    }

    private List<MetricDataSourceVO> listDataSourcesInternal(Long metricId) {
        List<RqMetricDataSource> links = metricDataSourceMapper.selectList(
                new LambdaQueryWrapper<RqMetricDataSource>()
                        .eq(RqMetricDataSource::getMetricId, metricId)
                        .orderByAsc(RqMetricDataSource::getPriority)
                        .orderByAsc(RqMetricDataSource::getEnv));
        // 同一指标绑定多个 env 时可能重复指向同一数据源，按 id 缓存避免重复调用 free-page
        Map<Long, MetaResolution<DataSourceMetaClient.FetchedDataSource>> cache = new HashMap<>();
        return links.stream()
                .map(link -> {
                    MetricDataSourceVO vo = metricConverter.toVO(link);
                    applyDataSourceMeta(vo, cache.computeIfAbsent(
                            link.getDataSourceId(), dataSourceMetaClient::resolve));
                    return vo;
                })
                .toList();
    }

    /**
     * 绑定接口的返回值也实时回填数据源名称与 stale，避免前端刚绑定就看到空名称。
     */
    private MetricDataSourceVO toEnrichedVO(RqMetricDataSource link) {
        MetricDataSourceVO vo = metricConverter.toVO(link);
        applyDataSourceMeta(vo, dataSourceMetaClient.resolve(link.getDataSourceId()));
        return vo;
    }

    private void applyDataSourceMeta(MetricDataSourceVO vo,
                                     MetaResolution<DataSourceMetaClient.FetchedDataSource> resolved) {
        DataSourceMetaClient.FetchedDataSource dataSource = resolved.value();
        if (dataSource != null) {
            vo.setDataSourceName(dataSource.name());
            if (vo.getDataSourceCode() == null || vo.getDataSourceCode().isBlank()) {
                vo.setDataSourceCode(dataSource.code());
            }
        }
        String staleReason = staleReasonOf(resolved);
        vo.setStale(staleReason != null);
        vo.setStaleReason(staleReason);
    }

    /**
     * 只有对方服务不可达时才标 unreachable；业务错误（1100 / 空 data）都视为目标已不存在。
     */
    private String staleReasonOf(MetaResolution<?> resolution) {
        if (resolution.ok()) {
            return null;
        }
        return resolution.status() == MetaResolution.Status.UNAVAILABLE
                ? STALE_UNREACHABLE : STALE_MISSING;
    }

    private void apply(RqMetric metric, MetricCreateDTO dto, boolean creating) {
        metric.setName(normalizeName(dto.getName()));
        metric.setDefinition(normalizeOptionalText(dto.getDefinition(),
                MAX_DEFINITION_CHARS, "definition"));
        metric.setUnit(normalizeOptionalText(dto.getUnit(), MAX_UNIT_CHARS, "unit"));
        metric.setCalcMode(normalizeEnum(dto.getCalcMode(), KnowledgeConstants.METRIC_CALC_MODES,
                KnowledgeConstants.CALC_MODE_REMOTE, "calcMode"));
        metric.setFormulaRef(normalizeOptionalText(dto.getFormulaRef(),
                MAX_FORMULA_CHARS, "formulaRef"));
        metric.setGranularity(normalizeOptionalEnum(dto.getGranularity(),
                KnowledgeConstants.METRIC_GRANULARITIES, "granularity"));
        metric.setDimensions(normalizeDimensions(dto.getDimensions()));
        metric.setModuleId(dto.getModuleId());
        if (creating || (dto.getStatus() != null && !dto.getStatus().isBlank())) {
            metric.setStatus(normalizeEnum(dto.getStatus(), KnowledgeConstants.METRIC_STATUSES,
                    KnowledgeConstants.METRIC_ACTIVE, "status"));
        }
    }

    private RqMetric requireMetric(Long id) {
        if (id == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "id 不能为空");
        }
        RqMetric metric = metricMapper.selectById(id);
        if (metric == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "指标不存在: " + id);
        }
        return metric;
    }

    private boolean existsCode(String code, Long excludeId) {
        return metricMapper.selectCount(new LambdaQueryWrapper<RqMetric>()
                .eq(RqMetric::getCode, code)
                .ne(excludeId != null, RqMetric::getId, excludeId)) > 0;
    }

    private RqMetricDataSource findLink(Long metricId, Long dataSourceId, String env) {
        return metricDataSourceMapper.selectOne(new LambdaQueryWrapper<RqMetricDataSource>()
                .eq(RqMetricDataSource::getMetricId, metricId)
                .eq(RqMetricDataSource::getDataSourceId, dataSourceId)
                .eq(RqMetricDataSource::getEnv, env));
    }

    private String normalizeCode(String value) {
        String code = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "code 只能包含字母、数字、下划线和连字符，长度 1–64");
        }
        return code;
    }

    private String normalizeName(String value) {
        String name = value == null ? "" : value.trim();
        if (name.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "name 不能为空");
        }
        if (name.length() > MAX_NAME_CHARS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "name 不能超过 " + MAX_NAME_CHARS + " 字符");
        }
        return name;
    }

    private String normalizeOptionalText(String value, int max, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        if (text.length() > max) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    field + " 不能超过 " + max + " 字符");
        }
        return text;
    }

    private List<String> normalizeDimensions(List<String> dimensions) {
        if (dimensions == null || dimensions.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : dimensions) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String dimension = raw.trim();
            if (dimension.length() > MAX_DIMENSION_CHARS) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "单个维度不能超过 " + MAX_DIMENSION_CHARS + " 字符");
            }
            result.add(dimension);
        }
        if (result.size() > MAX_DIMENSIONS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "维度数量不能超过 " + MAX_DIMENSIONS + " 个");
        }
        return new ArrayList<>(result);
    }

    private Map<String, Object> normalizeFieldMapping(Map<String, Object> fieldMapping) {
        if (fieldMapping == null || fieldMapping.isEmpty()) {
            return Map.of();
        }
        if (fieldMapping.size() > MAX_MAPPING_ENTRIES) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "fieldMapping 条目不能超过 " + MAX_MAPPING_ENTRIES + " 个");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : fieldMapping.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            if (key.isEmpty()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "fieldMapping 的字段名不能为空");
            }
            if (key.length() > MAX_MAPPING_KEY_CHARS) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "fieldMapping 字段名不能超过 " + MAX_MAPPING_KEY_CHARS + " 字符");
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    private List<FieldMappingDTO> normalizeFieldMappings(List<FieldMappingDTO> fieldMappings) {
        if (fieldMappings == null || fieldMappings.isEmpty()) {
            return List.of();
        }
        if (fieldMappings.size() > MAX_MAPPING_ENTRIES) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "fieldMappings 条目不能超过 " + MAX_MAPPING_ENTRIES + " 个");
        }
        List<FieldMappingDTO> result = new ArrayList<>();
        for (FieldMappingDTO raw : fieldMappings) {
            if (raw == null) {
                continue;
            }
            String sourcePath = trimToNull(raw.getSourcePath());
            String metricField = trimToNull(raw.getMetricField());
            if (sourcePath == null || metricField == null) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "fieldMappings 的 sourcePath 与 metricField 不能为空");
            }
            if (sourcePath.length() > MAX_MAPPING_KEY_CHARS || metricField.length() > MAX_MAPPING_KEY_CHARS) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "fieldMappings 字段路径不能超过 " + MAX_MAPPING_KEY_CHARS + " 字符");
            }
            FieldMappingDTO mapping = new FieldMappingDTO();
            mapping.setSourcePath(sourcePath);
            mapping.setMetricField(metricField);
            mapping.setTransform(trimToNull(raw.getTransform()));
            result.add(mapping);
        }
        return result;
    }

    private int normalizeStatus(Integer status) {        if (status == null) {
            return 1;
        }
        if (status != 0 && status != 1) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "status 只能是 0 或 1");
        }
        return status;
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

    @Override
    public List<MetricResolveVO> resolve(MetricResolveDTO dto) {
        int limit = dto == null || dto.getLimit() == null
                ? 10 : Math.min(Math.max(dto.getLimit(), 1), 50);
        List<String> codes = normalizeResolveCodes(dto == null ? null : dto.getCodes());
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
        Map<Long, List<String>> dataSourceCodes = loadResolveDataSourceCodes(
                metrics.stream().map(RqMetric::getId).toList());
        List<MetricResolveVO> result = new ArrayList<>(metrics.size());
        for (RqMetric metric : metrics) {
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
            vo.setDataSourceCodes(dataSourceCodes.getOrDefault(metric.getId(), List.of()));
            result.add(vo);
        }
        return result;
    }

    private List<String> normalizeResolveCodes(List<String> codes) {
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

    private Map<Long, List<String>> loadResolveDataSourceCodes(List<Long> metricIds) {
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
