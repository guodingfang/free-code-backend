package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.page.convert.MaterialSpaceConverter;
import com.free.page.mapper.PgMaterialMapper;
import com.free.page.mapper.PgMaterialSpaceMapper;
import com.free.page.model.dto.MaterialSpaceCreateDTO;
import com.free.page.model.dto.MaterialSpaceListDTO;
import com.free.page.model.dto.MaterialSpaceUpdateDTO;
import com.free.page.model.entity.PgMaterial;
import com.free.page.model.entity.PgMaterialSpace;
import com.free.page.model.vo.MaterialSpaceVO;
import com.free.page.service.MaterialSpaceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 物料空间实现。
 * <p>
 * 空间是物料的一级容器：所有登录用户都可以浏览、向任意空间上传物料；
 * 空间本身的改名/删除归空间所有者或 admin。默认空间 code=default 由启动任务
 * 自动创建，并把历史 space_id=0 的物料回填进去，保证老数据不丢。
 */
@Slf4j
@Service
public class MaterialSpaceServiceImpl implements MaterialSpaceService {

    private static final String DEFAULT_CODE = "default";
    private static final String DEFAULT_NAME = "默认空间";
    private static final int MAX_NAME_LENGTH = 100;
    private static final int MAX_CODE_LENGTH = 50;

    private final PgMaterialSpaceMapper mapper;
    private final PgMaterialMapper materialMapper;
    private final MaterialSpaceConverter converter;
    private final Object defaultLock = new Object();
    private volatile boolean backfilled = false;

    public MaterialSpaceServiceImpl(PgMaterialSpaceMapper mapper,
                                    PgMaterialMapper materialMapper,
                                    MaterialSpaceConverter converter) {
        this.mapper = mapper;
        this.materialMapper = materialMapper;
        this.converter = converter;
    }

    @Override
    public List<MaterialSpaceVO> list(MaterialSpaceListDTO dto) {
        ensureDefaultSpace();
        String keyword = dto == null || dto.getKeyword() == null ? null : dto.getKeyword().trim();
        LambdaQueryWrapper<PgMaterialSpace> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(PgMaterialSpace::getName, keyword)
                    .or().like(PgMaterialSpace::getCode, keyword));
        }
        // 按模块筛选：只返回关联到该模块的空间（默认空间不会绑定模块，因此天然被排除）。
        // 前端「模块详情 → 关联空间」与编辑器物料选择器都用这个筛选，避免拉全量再在内存过滤。
        if (dto != null && dto.getModuleId() != null) {
            wrapper.eq(PgMaterialSpace::getModuleId, dto.getModuleId());
        }
        wrapper.orderByDesc(PgMaterialSpace::getIsDefault)
                .orderByAsc(PgMaterialSpace::getSort)
                .orderByAsc(PgMaterialSpace::getCreatedAt);
        List<PgMaterialSpace> spaces = mapper.selectList(wrapper);

        Map<Long, Long> counts = new HashMap<>();
        for (PgMaterialMapper.SpaceCount row : materialMapper.countBySpace()) {
            if (row.getSpaceId() != null) {
                counts.put(row.getSpaceId(), row.getMaterialCount() == null ? 0L : row.getMaterialCount());
            }
        }
        return spaces.stream()
                .map(space -> converter.toVO(space, counts.getOrDefault(space.getId(), 0L)))
                .collect(Collectors.toList());
    }

    @Override
    public MaterialSpaceVO detail(Long id) {
        PgMaterialSpace space = requireActive(id);
        long count = materialMapper.selectCount(new LambdaQueryWrapper<PgMaterial>()
                .eq(PgMaterial::getSpaceId, id));
        return converter.toVO(space, count);
    }

    @Override
    @Transactional
    public MaterialSpaceVO create(MaterialSpaceCreateDTO dto, Long userId, String username) {
        if (userId == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "未登录，无法创建空间");
        }
        String name = normalizeName(dto.getName());
        String code = dto.getCode() == null || dto.getCode().isBlank()
                ? generateCode() : normalizeCode(dto.getCode());
        ensureCodeAvailable(code, null);

        PgMaterialSpace space = new PgMaterialSpace();
        space.setName(name);
        space.setCode(code);
        space.setDescription(normalizeDescription(dto.getDescription()));
        space.setSort(dto.getSort() == null ? 0 : dto.getSort());
        space.setModuleId(positiveOrNull(dto.getModuleId()));
        space.setOwnerId(userId);
        space.setOwnerName(username);
        space.setIsDefault(0);
        space.setDeleted(0);
        try {
            mapper.insert(space);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "空间编码已存在: " + code);
        }
        return converter.toVO(space, 0L);
    }

    @Override
    @Transactional
    public MaterialSpaceVO update(MaterialSpaceUpdateDTO dto, Long userId, String username) {
        PgMaterialSpace space = requireActive(dto.getId());
        assertCanManage(space, userId, username);
        if (dto.getName() != null) {
            space.setName(normalizeName(dto.getName()));
        }
        if (dto.getCode() != null) {
            String code = normalizeCode(dto.getCode());
            ensureCodeAvailable(code, space.getId());
            space.setCode(code);
        }
        if (dto.getDescription() != null) {
            space.setDescription(normalizeDescription(dto.getDescription()));
        }
        if (dto.getSort() != null) {
            space.setSort(dto.getSort());
        }
        if (dto.getModuleId() != null) {
            if (space.getIsDefault() != null && space.getIsDefault() == 1) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR, "默认空间不绑定模块");
            }
            space.setModuleId(positiveOrNull(dto.getModuleId()));
        }
        try {
            mapper.updateById(space);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "空间编码已存在: " + space.getCode());
        }
        long count = materialMapper.selectCount(new LambdaQueryWrapper<PgMaterial>()
                .eq(PgMaterial::getSpaceId, space.getId()));
        return converter.toVO(space, count);
    }

    @Override
    @Transactional
    public void delete(Long id, Long userId, String username) {
        PgMaterialSpace space = requireActive(id);
        if (space.getIsDefault() != null && space.getIsDefault() == 1) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "默认空间不能删除");
        }
        assertCanManage(space, userId, username);
        long count = materialMapper.selectCount(new LambdaQueryWrapper<PgMaterial>()
                .eq(PgMaterial::getSpaceId, id));
        if (count > 0) {
            throw new BusinessException(ResultCode.REFERENCE_CONFLICT,
                    "空间下还有 " + count + " 个物料，请先迁移或删除后再删空间");
        }
        mapper.deleteById(id);
    }

    @Override
    public PgMaterialSpace ensureDefaultSpace() {
        PgMaterialSpace space = findDefault();
        if (space == null) {
            synchronized (defaultLock) {
                space = findDefault();
                if (space == null) {
                    PgMaterialSpace created = new PgMaterialSpace();
                    created.setCode(DEFAULT_CODE);
                    created.setName(DEFAULT_NAME);
                    created.setOwnerId(0L);
                    created.setOwnerName("system");
                    created.setIsDefault(1);
                    created.setSort(0);
                    created.setDeleted(0);
                    try {
                        mapper.insert(created);
                        space = created;
                    } catch (DuplicateKeyException e) {
                        space = findDefault();
                    }
                }
            }
        }
        if (space != null && !backfilled) {
            int updated = materialMapper.backfillSpaceId(space.getId());
            backfilled = true;
            if (updated > 0) {
                log.info("历史物料已回填到默认空间: spaceId={}, count={}", space.getId(), updated);
            }
        }
        return space;
    }

    @Override
    public PgMaterialSpace requireActive(Long id) {
        if (id == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "空间不存在");
        }
        PgMaterialSpace space = mapper.selectById(id);
        if (space == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "空间不存在");
        }
        return space;
    }

    @Override
    public Map<Long, String> nameMap(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<Long> distinct = ids.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        return mapper.selectBatchIds(distinct).stream()
                .collect(Collectors.toMap(PgMaterialSpace::getId, PgMaterialSpace::getName, (a, b) -> a));
    }

    @Override
    public List<Long> idsForModule(Long moduleId) {
        if (moduleId == null) {
            return List.of();
        }
        // 只算「关联到该模块」的空间，不再附带默认共享空间：
        // 默认空间不可绑定模块，编辑器的物料选择器也只列关联空间，AI 生成沿用同一口径。
        List<PgMaterialSpace> spaces = mapper.selectList(new LambdaQueryWrapper<PgMaterialSpace>()
                .eq(PgMaterialSpace::getModuleId, moduleId));
        List<Long> ids = new ArrayList<>();
        for (PgMaterialSpace space : spaces) {
            if (space.getId() != null) {
                ids.add(space.getId());
            }
        }
        return ids;
    }

    @Override
    public List<String> spaceIdsForModule(Long moduleId) {
        if (moduleId == null) {
            return List.of();
        }
        return mapper.selectList(new LambdaQueryWrapper<PgMaterialSpace>()
                        .eq(PgMaterialSpace::getModuleId, moduleId)
                        .orderByAsc(PgMaterialSpace::getSort)
                        .orderByAsc(PgMaterialSpace::getCreatedAt)
                        .orderByAsc(PgMaterialSpace::getId))
                .stream()
                .map(space -> String.valueOf(space.getId()))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public List<String> setSpaceIdsForModule(Long moduleId, List<Long> spaceIds) {
        if (moduleId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "moduleId 不能为空");
        }
        List<Long> wanted = new ArrayList<>();
        if (spaceIds != null) {
            for (Long id : spaceIds) {
                if (id != null && !wanted.contains(id)) {
                    wanted.add(id);
                }
            }
        }
        Map<Long, PgMaterialSpace> byId = new HashMap<>();
        if (!wanted.isEmpty()) {
            for (PgMaterialSpace space : mapper.selectBatchIds(wanted)) {
                byId.put(space.getId(), space);
            }
            for (Long id : wanted) {
                PgMaterialSpace space = byId.get(id);
                if (space == null) {
                    throw new BusinessException(ResultCode.PARAM_ERROR, "物料空间不存在: " + id);
                }
                if (space.getIsDefault() != null && space.getIsDefault() == 1) {
                    throw new BusinessException(ResultCode.BUSINESS_ERROR, "默认空间不可关联模块");
                }
            }
        }
        // 1) 原本属于本模块、这次不在目标列表里的 → 解除绑定。
        //    必须显式 set(moduleId, null)：MyBatis-Plus updateById 默认忽略 null 字段。
        List<PgMaterialSpace> current = mapper.selectList(new LambdaQueryWrapper<PgMaterialSpace>()
                .eq(PgMaterialSpace::getModuleId, moduleId));
        for (PgMaterialSpace space : current) {
            if (wanted.contains(space.getId())) {
                continue;
            }
            mapper.update(null, new LambdaUpdateWrapper<PgMaterialSpace>()
                    .eq(PgMaterialSpace::getId, space.getId())
                    .set(PgMaterialSpace::getModuleId, null));
        }
        // 2) 目标空间：未绑定的直接绑定；绑定到其它模块的改绑到本模块（单值模型，
        //    与前端弹窗「已绑定其他模块」的提示一致）。
        for (Long id : wanted) {
            PgMaterialSpace space = byId.get(id);
            if (moduleId.equals(space.getModuleId())) {
                continue;
            }
            mapper.update(null, new LambdaUpdateWrapper<PgMaterialSpace>()
                    .eq(PgMaterialSpace::getId, id)
                    .set(PgMaterialSpace::getModuleId, moduleId));
        }
        return wanted.stream().map(String::valueOf).collect(Collectors.toList());
    }

    private static Long positiveOrNull(Long moduleId) {
        return moduleId == null || moduleId <= 0 ? null : moduleId;
    }

    private PgMaterialSpace findDefault() {
        return mapper.selectOne(new LambdaQueryWrapper<PgMaterialSpace>()
                .eq(PgMaterialSpace::getCode, DEFAULT_CODE)
                .last("LIMIT 1"));
    }

    private void assertCanManage(PgMaterialSpace space, Long userId, String username) {
        if (userId != null && userId.equals(space.getOwnerId())) {
            return;
        }
        if (StringUtils.hasText(username) && "admin".equalsIgnoreCase(username)) {
            return;
        }
        throw new BusinessException(ResultCode.NO_PERMISSION, "只能管理自己创建的空间");
    }

    private String normalizeName(String name) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "空间名称不能为空");
        }
        if (value.length() > MAX_NAME_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "空间名称不能超过 100 个字符");
        }
        return value;
    }

    private String normalizeCode(String code) {
        String value = code == null ? "" : code.trim();
        if (value.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "空间编码不能为空");
        }
        if (value.length() > MAX_CODE_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "空间编码不能超过 50 个字符");
        }
        return value;
    }

    private String normalizeDescription(String description) {
        if (description == null) {
            return null;
        }
        String value = description.trim();
        if (value.length() > 255) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "空间说明不能超过 255 个字符");
        }
        return value.isEmpty() ? null : value;
    }

    private String generateCode() {
        return "space_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private void ensureCodeAvailable(String code, Long excludeId) {
        long count = mapper.selectCount(new LambdaQueryWrapper<PgMaterialSpace>()
                .eq(PgMaterialSpace::getCode, code)
                .ne(excludeId != null, PgMaterialSpace::getId, excludeId));
        if (count > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "空间编码已存在: " + code);
        }
    }
}
