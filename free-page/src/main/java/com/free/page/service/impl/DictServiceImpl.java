package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgDictMapper;
import com.free.page.mapper.PgModuleDictMapper;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.model.dto.DictCreateDTO;
import com.free.page.model.dto.DictUpdateDTO;
import com.free.page.model.entity.PgDict;
import com.free.page.model.entity.PgModule;
import com.free.page.model.entity.PgModuleDict;
import com.free.page.model.vo.DictVO;
import com.free.page.service.DictService;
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
public class DictServiceImpl implements DictService {

    private final PgDictMapper mapper;
    private final PgModuleDictMapper relationMapper;
    private final PgModuleMapper moduleMapper;

    @Override
    public PageResult<DictVO> list(Integer page, Integer pageSize, String keyword, Long moduleId,
                                   List<Long> moduleIds, String dictType) {
        Page<PgDict> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);
        String normalizedDictType = dictType != null && !dictType.isBlank() ? dictType.trim() : null;
        LambdaQueryWrapper<PgDict> wrapper = new LambdaQueryWrapper<PgDict>()
                .like(keyword != null && !keyword.isEmpty(), PgDict::getDictTypeName, keyword)
                .eq(normalizedDictType != null, PgDict::getDictType, normalizedDictType)
                .orderByDesc(PgDict::getUpdatedAt);

        Set<Long> filterIds = resolveResourceIdFilter(moduleId, moduleIds);
        if (filterIds != null && filterIds.isEmpty()) {
            return PageResult.of(List.of(), 0);
        }
        if (filterIds != null) {
            wrapper.in(PgDict::getId, filterIds);
        }

        Page<PgDict> result = mapper.selectPage(pageParam, wrapper);
        Map<Long, List<Long>> moduleIdsByResource = loadModuleIdMap(
                result.getRecords().stream().map(PgDict::getId).toList());
        List<DictVO> voList = result.getRecords().stream()
                .map(e -> toVO(e, moduleIdsByResource.getOrDefault(e.getId(), List.of())))
                .collect(Collectors.toList());
        return PageResult.of(voList, result.getTotal());
    }

    @Override
    @Transactional
    public DictVO create(DictCreateDTO dto) {
        String dictType = normalizeRequiredCode(dto.getDictType());
        ensureDictTypeAvailable(dictType, null);

        PgDict entity = new PgDict();
        BeanUtils.copyProperties(dto, entity);
        entity.setDictType(dictType);
        try {
            mapper.insert(entity);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "字典类型已存在: " + dictType);
        }

        List<Long> moduleIds = normalizeModuleIds(dto.getModuleIds());
        insertRelations(entity.getId(), moduleIds);
        return toVO(entity, moduleIds);
    }

    @Override
    public DictVO getById(Long id) {
        PgDict entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "字典不存在");
        List<Long> moduleIds = loadModuleIdMap(List.of(id)).getOrDefault(id, List.of());
        return toVO(entity, moduleIds);
    }

    @Override
    @Transactional
    public DictVO update(DictUpdateDTO dto) {
        PgDict entity = mapper.selectById(dto.getId());
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "字典不存在");
        // 部分更新：只覆盖请求体中显式传入的字段
        if (dto.getDictType() != null) {
            String dictType = normalizeRequiredCode(dto.getDictType());
            ensureDictTypeAvailable(dictType, entity.getId());
            entity.setDictType(dictType);
        }
        if (dto.getDictTypeName() != null) entity.setDictTypeName(dto.getDictTypeName());
        if (dto.getItems() != null) entity.setItems(dto.getItems());
        if (dto.getRemark() != null) entity.setRemark(dto.getRemark());
        try {
            mapper.updateById(entity);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "字典类型已存在: " + entity.getDictType());
        }

        List<Long> moduleIds;
        if (dto.getModuleIds() != null) {
            moduleIds = normalizeModuleIds(dto.getModuleIds());
            relationMapper.delete(new LambdaQueryWrapper<PgModuleDict>()
                    .eq(PgModuleDict::getDictId, entity.getId()));
            insertRelations(entity.getId(), moduleIds);
        } else {
            moduleIds = loadModuleIdMap(List.of(entity.getId())).getOrDefault(entity.getId(), List.of());
        }
        return toVO(entity, moduleIds);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        PgDict entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "字典不存在");
        relationMapper.delete(new LambdaQueryWrapper<PgModuleDict>()
                .eq(PgModuleDict::getDictId, id));
        mapper.deleteById(id);
    }

    /**
     * dictType 是页面绑定字典的业务键，必须全局唯一（只约束未删除行）。
     * 预检查负责给出可读错误；并发下仍可能穿透，由唯一索引兜底。
     */
    private void ensureDictTypeAvailable(String dictType, Long excludeId) {
        long count = mapper.selectCount(new LambdaQueryWrapper<PgDict>()
                .eq(PgDict::getDictType, dictType)
                .ne(excludeId != null, PgDict::getId, excludeId));
        if (count > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "字典类型已存在: " + dictType);
        }
    }

    private String normalizeRequiredCode(String dictType) {
        String normalized = dictType == null ? "" : dictType.trim();
        if (normalized.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "字典类型不能为空");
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
            result = relationMapper.selectList(new LambdaQueryWrapper<PgModuleDict>()
                            .eq(PgModuleDict::getModuleId, moduleId))
                    .stream().map(PgModuleDict::getDictId).collect(Collectors.toSet());
            if (result.isEmpty()) return result;
        }
        if (moduleIds != null && !moduleIds.isEmpty()) {
            Set<Long> multi = relationMapper.selectList(new LambdaQueryWrapper<PgModuleDict>()
                            .in(PgModuleDict::getModuleId, moduleIds))
                    .stream().map(PgModuleDict::getDictId).collect(Collectors.toSet());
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

        List<PgModuleDict> relations = relationMapper.selectList(
                new LambdaQueryWrapper<PgModuleDict>()
                        .in(PgModuleDict::getDictId, resourceIds)
                        .orderByAsc(PgModuleDict::getModuleId));
        if (relations.isEmpty()) return Map.of();

        // selectBatchIds 会自动过滤逻辑删除的模块
        Set<Long> liveModuleIds = moduleMapper.selectBatchIds(
                        relations.stream().map(PgModuleDict::getModuleId).collect(Collectors.toSet()))
                .stream().map(PgModule::getId).collect(Collectors.toSet());

        Map<Long, List<Long>> result = new HashMap<>();
        for (PgModuleDict relation : relations) {
            if (!liveModuleIds.contains(relation.getModuleId())) continue;
            result.computeIfAbsent(relation.getDictId(), k -> new ArrayList<>())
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
            PgModuleDict relation = new PgModuleDict();
            relation.setModuleId(moduleId);
            relation.setDictId(resourceId);
            relationMapper.insert(relation);
        }
    }

    private DictVO toVO(PgDict entity, List<Long> moduleIds) {
        return DictVO.builder()
                .id(String.valueOf(entity.getId()))
                .dictType(entity.getDictType())
                .dictTypeName(entity.getDictTypeName())
                .moduleIds(moduleIds != null ? moduleIds : List.of())
                .items(entity.getItems())
                .remark(entity.getRemark())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}
