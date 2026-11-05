package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgDataSourceMapper;
import com.free.page.mapper.PgModuleDataSourceMapper;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.model.dto.DataSourceCreateDTO;
import com.free.page.model.dto.DataSourceUpdateDTO;
import com.free.page.model.entity.PgDataSource;
import com.free.page.model.entity.PgModule;
import com.free.page.model.entity.PgModuleDataSource;
import com.free.page.model.vo.DataSourceVO;
import com.free.page.service.DataSourceService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DataSourceServiceImpl implements DataSourceService {

    private final PgDataSourceMapper mapper;
    private final PgModuleDataSourceMapper relationMapper;
    private final PgModuleMapper moduleMapper;

    @Override
    public PageResult<DataSourceVO> list(Integer page, Integer pageSize, String keyword, Long moduleId, List<Long> moduleIds) {
        Page<PgDataSource> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);
        LambdaQueryWrapper<PgDataSource> wrapper = new LambdaQueryWrapper<PgDataSource>()
                .like(keyword != null && !keyword.isEmpty(), PgDataSource::getName, keyword)
                .orderByDesc(PgDataSource::getUpdatedAt);

        Set<Long> filterIds = resolveResourceIdFilter(moduleId, moduleIds);
        if (filterIds != null && filterIds.isEmpty()) {
            return PageResult.of(List.of(), 0);
        }
        if (filterIds != null) {
            wrapper.in(PgDataSource::getId, filterIds);
        }

        Page<PgDataSource> result = mapper.selectPage(pageParam, wrapper);
        Map<Long, List<Long>> moduleIdsByResource = loadModuleIdMap(
                result.getRecords().stream().map(PgDataSource::getId).toList());
        List<DataSourceVO> voList = result.getRecords().stream()
                .map(e -> toVO(e, moduleIdsByResource.getOrDefault(e.getId(), List.of())))
                .collect(Collectors.toList());
        return PageResult.of(voList, result.getTotal());
    }

    @Override
    @Transactional
    public DataSourceVO create(DataSourceCreateDTO dto) {
        String code = normalizeRequiredCode(dto.getCode());
        ensureCodeAvailable(code, null);

        PgDataSource entity = new PgDataSource();
        BeanUtils.copyProperties(dto, entity);
        entity.setCode(code);
        try {
            mapper.insert(entity);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "数据源编码已存在: " + code);
        }

        List<Long> moduleIds = normalizeModuleIds(dto.getModuleIds());
        insertRelations(entity.getId(), moduleIds);
        return toVO(entity, moduleIds);
    }

    @Override
    public DataSourceVO getById(Long id) {
        PgDataSource entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "数据源不存在");
        List<Long> moduleIds = loadModuleIdMap(List.of(id)).getOrDefault(id, List.of());
        return toVO(entity, moduleIds);
    }

    @Override
    @Transactional
    public DataSourceVO update(DataSourceUpdateDTO dto) {
        PgDataSource entity = mapper.selectById(dto.getId());
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "数据源不存在");
        // 部分更新：只覆盖请求体中显式传入的字段
        if (dto.getCode() != null) {
            String code = normalizeRequiredCode(dto.getCode());
            ensureCodeAvailable(code, entity.getId());
            entity.setCode(code);
        }
        if (dto.getName() != null) entity.setName(dto.getName());
        if (dto.getStatus() != null) entity.setStatus(dto.getStatus());
        if (dto.getSourceType() != null) entity.setSourceType(dto.getSourceType());
        if (dto.getUrl() != null) entity.setUrl(dto.getUrl());
        if (dto.getMethod() != null) entity.setMethod(dto.getMethod());
        if (dto.getHeaders() != null) entity.setHeaders(dto.getHeaders());
        if (dto.getParams() != null) entity.setParams(dto.getParams());
        if (dto.getBody() != null) entity.setBody(dto.getBody());
        if (dto.getResult() != null) entity.setResult(dto.getResult());
        if (dto.getMockData() != null) entity.setMockData(dto.getMockData());
        if (dto.getInterceptors() != null) entity.setInterceptors(dto.getInterceptors());
        if (dto.getContract() != null) entity.setContract(dto.getContract());
        try {
            mapper.updateById(entity);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "数据源编码已存在: " + entity.getCode());
        }

        List<Long> moduleIds;
        if (dto.getModuleIds() != null) {
            moduleIds = normalizeModuleIds(dto.getModuleIds());
            relationMapper.delete(new LambdaQueryWrapper<PgModuleDataSource>()
                    .eq(PgModuleDataSource::getDataSourceId, entity.getId()));
            insertRelations(entity.getId(), moduleIds);
        } else {
            moduleIds = loadModuleIdMap(List.of(entity.getId())).getOrDefault(entity.getId(), List.of());
        }
        return toVO(entity, moduleIds);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        PgDataSource entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "数据源不存在");
        relationMapper.delete(new LambdaQueryWrapper<PgModuleDataSource>()
                .eq(PgModuleDataSource::getDataSourceId, id));
        mapper.deleteById(id);
    }

    /**
     * code 是页面绑定数据源的业务键，必须全局唯一（只约束未删除行）。
     * 预检查负责给出可读错误；并发下仍可能穿透，由唯一索引兜底。
     */
    private void ensureCodeAvailable(String code, Long excludeId) {
        long count = mapper.selectCount(new LambdaQueryWrapper<PgDataSource>()
                .eq(PgDataSource::getCode, code)
                .ne(excludeId != null, PgDataSource::getId, excludeId));
        if (count > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "数据源编码已存在: " + code);
        }
    }

    private String normalizeRequiredCode(String code) {
        String normalized = code == null ? "" : code.trim();
        if (normalized.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "数据源编码不能为空");
        }
        return normalized;
    }

    /**
     * 解析模块筛选条件：null 表示不筛选；空集合表示无匹配结果。
     * 同时传 moduleId 与 moduleIds 时取交集。
     */
    private Set<Long> resolveResourceIdFilter(Long moduleId, List<Long> moduleIds) {
        Set<Long> result = null;
        if (moduleId != null) {
            result = relationMapper.selectList(new LambdaQueryWrapper<PgModuleDataSource>()
                            .eq(PgModuleDataSource::getModuleId, moduleId))
                    .stream().map(PgModuleDataSource::getDataSourceId).collect(Collectors.toSet());
            if (result.isEmpty()) return result;
        }
        if (moduleIds != null && !moduleIds.isEmpty()) {
            Set<Long> multi = relationMapper.selectList(new LambdaQueryWrapper<PgModuleDataSource>()
                            .in(PgModuleDataSource::getModuleId, moduleIds))
                    .stream().map(PgModuleDataSource::getDataSourceId).collect(Collectors.toSet());
            if (multi.isEmpty()) return multi;
            if (result == null) {
                result = multi;
            } else {
                result.retainAll(multi);
            }
        }
        return result;
    }

    private Map<Long, List<Long>> loadModuleIdMap(List<Long> resourceIds) {
        if (resourceIds == null || resourceIds.isEmpty()) return Map.of();

        List<PgModuleDataSource> relations = relationMapper.selectList(
                new LambdaQueryWrapper<PgModuleDataSource>()
                        .in(PgModuleDataSource::getDataSourceId, resourceIds)
                        .orderByAsc(PgModuleDataSource::getModuleId));
        if (relations.isEmpty()) return Map.of();

        // selectBatchIds 会自动过滤逻辑删除的模块
        Set<Long> liveModuleIds = moduleMapper.selectBatchIds(
                        relations.stream().map(PgModuleDataSource::getModuleId).collect(Collectors.toSet()))
                .stream().map(PgModule::getId).collect(Collectors.toSet());

        Map<Long, List<Long>> result = new HashMap<>();
        for (PgModuleDataSource relation : relations) {
            if (!liveModuleIds.contains(relation.getModuleId())) continue;
            result.computeIfAbsent(relation.getDataSourceId(), k -> new ArrayList<>())
                    .add(relation.getModuleId());
        }
        return result;
    }

    private List<Long> normalizeModuleIds(List<Long> moduleIds) {
        if (moduleIds == null || moduleIds.isEmpty()) return List.of();
        List<Long> distinct = moduleIds.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) return List.of();

        Set<Long> live = moduleMapper.selectBatchIds(distinct).stream()
                .map(PgModule::getId).collect(Collectors.toSet());
        List<Long> missing = distinct.stream().filter(id -> !live.contains(id)).toList();
        if (!missing.isEmpty()) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在: " + missing);
        }
        return distinct;
    }

    private void insertRelations(Long resourceId, List<Long> moduleIds) {
        for (Long moduleId : moduleIds) {
            PgModuleDataSource relation = new PgModuleDataSource();
            relation.setModuleId(moduleId);
            relation.setDataSourceId(resourceId);
            relationMapper.insert(relation);
        }
    }

    private DataSourceVO toVO(PgDataSource entity, List<Long> moduleIds) {
        return DataSourceVO.builder()
                .id(String.valueOf(entity.getId()))
                .code(entity.getCode())
                .name(entity.getName())
                .moduleIds(moduleIds != null ? moduleIds : List.of())
                .status(entity.getStatus())
                .sourceType(entity.getSourceType())
                .url(entity.getUrl())
                .method(entity.getMethod())
                .headers(entity.getHeaders())
                .params(entity.getParams())
                .body(entity.getBody())
                .result(entity.getResult())
                .mockData(entity.getMockData())
                .interceptors(entity.getInterceptors())
                .contract(entity.getContract())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}
