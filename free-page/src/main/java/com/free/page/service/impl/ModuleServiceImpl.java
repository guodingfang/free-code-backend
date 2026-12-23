package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.page.convert.ModuleConverter;
import com.free.page.mapper.PgModuleDataSourceMapper;
import com.free.page.mapper.PgModuleDictMapper;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.mapper.PgModuleVariableMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.model.dto.ModuleCreateDTO;
import com.free.page.model.entity.PgModule;
import com.free.page.model.entity.PgModuleDataSource;
import com.free.page.model.entity.PgModuleDict;
import com.free.page.model.entity.PgModuleVariable;
import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgStyleSet;
import com.free.page.model.vo.ModuleVO;
import com.free.page.service.MaterialSpaceService;
import com.free.page.service.ModuleService;
import com.free.page.service.StyleSetService;
import com.free.page.util.PagePathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class ModuleServiceImpl implements ModuleService {

    private final PgModuleMapper moduleMapper;
    private final PgModuleVariableMapper moduleVariableMapper;
    private final PgModuleDataSourceMapper moduleDataSourceMapper;
    private final PgModuleDictMapper moduleDictMapper;
    private final PgPageMapper pageMapper;
    private final MaterialSpaceService materialSpaceService;
    private final StyleSetService styleSetService;
    private final ModuleConverter moduleConverter;

    @Override
    public List<ModuleVO> list() {
        List<PgModule> modules = moduleMapper.selectList(
                new LambdaQueryWrapper<PgModule>()
                        .orderByAsc(PgModule::getId)
        );
        return modules.stream().map(this::toVO).collect(Collectors.toList());
    }

    @Override
    @Transactional
    public ModuleVO create(ModuleCreateDTO dto) {
        Long count = moduleMapper.selectCount(
                new LambdaQueryWrapper<PgModule>().eq(PgModule::getCode, dto.getCode())
        );
        if (count > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "模块编码已存在");
        }
        String slug = resolveSlug(dto.getSlug(), dto.getCode(), null);

        PgModule module = new PgModule();
        module.setCode(dto.getCode());
        module.setSlug(slug);
        module.setName(dto.getName());
        module.setDescription(dto.getDescription());
        module.setStatus(dto.getStatus() != null ? dto.getStatus() : 1);
        module.setLeader(dto.getLeader());
        module.setIcon(dto.getIcon());
        module.setEnvs(dto.getEnvs());
        module.setStyleSetIds(dto.getStyleSetIds());
        module.setDefaultDictScopes(dto.getDefaultDictScopes());
        module.setInterceptors(dto.getInterceptors());
        module.setExtensions(normalizeExtensions(dto.getExtensions()));
        module.setExtensionConfigs(dto.getExtensionConfigs() != null
                ? dto.getExtensionConfigs() : new LinkedHashMap<>());
        try {
            moduleMapper.insert(module);
        } catch (DataIntegrityViolationException e) {
            throw new BusinessException(ResultCode.MODULE_SLUG_DUPLICATED,
                    "模块 slug 已存在: " + slug);
        }
        if (dto.getMaterialSpaceIds() != null) {
            materialSpaceService.setSpaceIdsForModule(module.getId(),
                    parseSpaceIds(dto.getMaterialSpaceIds()));
        }

        return toVO(module);
    }

    @Override
    public ModuleVO getById(Long id) {
        ModuleVO module = getByIdOrNull(id);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        return module;
    }

    @Override
    public ModuleVO getByIdOrNull(Long id) {
        if (id == null) {
            return null;
        }
        PgModule module = moduleMapper.selectById(id);
        return module != null ? toVO(module) : null;
    }

    @Override
    public ModuleVO getBySlug(String slug) {
        ModuleVO module = getBySlugOrNull(slug);
        if (module == null) {
            throw new BusinessException(ResultCode.MODULE_SLUG_NOT_FOUND, "模块不存在");
        }
        return module;
    }

    @Override
    public ModuleVO getBySlugOrNull(String slug) {
        if (slug == null || slug.isBlank()) {
            return null;
        }
        String wanted;
        try {
            wanted = PagePathSupport.normalizeAndValidateSlug(slug);
        } catch (BusinessException e) {
            // slug 格式非法等价于「没有这个模块」，不要把参数错误暴露给匿名渲染器
            return null;
        }
        PgModule module = moduleMapper.selectOne(
                new LambdaQueryWrapper<PgModule>().eq(PgModule::getSlug, wanted));
        if (module == null) {
            // 存量模块可能还没回填 slug（SlugBackfillRunner 之前 / 回填失败的场景）：
            // 用 code 生成的 kebab 兜底。模块表很小，全量比对可接受。
            module = moduleMapper.selectList(new LambdaQueryWrapper<PgModule>().isNull(PgModule::getSlug))
                    .stream()
                    .filter(candidate -> wanted.equals(PagePathSupport.slugFromCode(candidate.getCode())))
                    .findFirst()
                    .orElse(null);
            persistSlugQuietly(module, wanted);
        }
        return module != null ? toVO(module) : null;
    }

    /**
     * 懒回填：把算出来的 slug 写回库；写不进去（并发 / 唯一键冲突）只记日志，不影响本次读取。
     */
    private void persistSlugQuietly(PgModule module, String slug) {
        if (module == null || slug == null) {
            return;
        }
        try {
            PgModule patch = new PgModule();
            patch.setId(module.getId());
            patch.setSlug(slug);
            moduleMapper.updateById(patch);
            module.setSlug(slug);
        } catch (Exception e) {
            log.warn("模块 slug 懒回填失败（不影响读取）: id={}, slug={}, err={}",
                    module.getId(), slug, e.getMessage());
        }
    }

    @Override
    @Transactional
    public ModuleVO update(Long id, ModuleCreateDTO dto) {
        PgModule module = moduleMapper.selectById(id);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        if (dto.getCode() != null) module.setCode(dto.getCode());
        if (dto.getSlug() != null) {
            module.setSlug(resolveSlug(dto.getSlug(), module.getCode(), id));
        }
        if (dto.getName() != null) module.setName(dto.getName());
        if (dto.getDescription() != null) module.setDescription(dto.getDescription());
        if (dto.getStatus() != null) module.setStatus(dto.getStatus());
        if (dto.getLeader() != null) module.setLeader(dto.getLeader());
        if (dto.getIcon() != null) module.setIcon(dto.getIcon());
        if (dto.getEnvs() != null) module.setEnvs(dto.getEnvs());
        if (dto.getStyleSetIds() != null) module.setStyleSetIds(dto.getStyleSetIds());
        if (dto.getDefaultDictScopes() != null) module.setDefaultDictScopes(dto.getDefaultDictScopes());
        if (dto.getInterceptors() != null) module.setInterceptors(dto.getInterceptors());
        if (dto.getExtensions() != null) module.setExtensions(normalizeExtensions(dto.getExtensions()));
        if (dto.getExtensionConfigs() != null) module.setExtensionConfigs(dto.getExtensionConfigs());
        try {
            moduleMapper.updateById(module);
        } catch (DataIntegrityViolationException e) {
            throw new BusinessException(ResultCode.MODULE_SLUG_DUPLICATED,
                    "模块 slug 已存在: " + module.getSlug());
        }
        if (dto.getMaterialSpaceIds() != null) {
            materialSpaceService.setSpaceIdsForModule(id, parseSpaceIds(dto.getMaterialSpaceIds()));
        }

        return toVO(module);
    }

    @Override
    @Transactional
    public ModuleVO setMaterialSpaces(Long moduleId, List<String> spaceIds) {
        if (moduleId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "moduleId 不能为空");
        }
        PgModule module = moduleMapper.selectById(moduleId);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        materialSpaceService.setSpaceIdsForModule(moduleId, parseSpaceIds(spaceIds));
        return toVO(module);
    }

    @Override
    @Transactional
    public ModuleVO setStyleSets(Long moduleId, List<String> styleSetIds) {
        if (moduleId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "moduleId 不能为空");
        }
        PgModule module = moduleMapper.selectById(moduleId);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        List<Long> ids = parseStyleSetIds(styleSetIds);
        if (!ids.isEmpty()) {
            Set<Long> found = styleSetService.listByIds(ids).stream()
                    .map(PgStyleSet::getId)
                    .collect(Collectors.toSet());
            List<Long> missing = ids.stream().filter(id -> !found.contains(id)).toList();
            if (!missing.isEmpty()) {
                throw new BusinessException(ResultCode.NOT_FOUND,
                        "样式集不存在: " + missing.stream().map(String::valueOf)
                                .collect(Collectors.joining(", ")));
            }
        }
        module.setStyleSetIds(ids);
        moduleMapper.updateById(module);
        return toVO(module);
    }

    /**
     * 模块 VO 统一补上关联空间：detail / list / 保存后的返回都要带 materialSpaceIds，
     * 前端「模块详情 → 关联空间」据此回填多选框，不必再拉全量空间自己过滤。
     */
    private ModuleVO toVO(PgModule module) {
        ModuleVO vo = moduleConverter.toVO(module);
        vo.setMaterialSpaceIds(materialSpaceService.spaceIdsForModule(module.getId()));
        // 存量模块 extensions 为 NULL：统一按 [] 返回，前端无需区分缺失字段与空数组
        vo.setExtensions(module.getExtensions() == null ? List.of() : module.getExtensions());
        // 存量模块 extensionConfigs 为 NULL：统一按 {} 返回；内部结构原样透传，不做解析 / 校验
        vo.setExtensionConfigs(module.getExtensionConfigs() == null
                ? Map.of() : module.getExtensionConfigs());
        return vo;
    }

    /**
     * 扩展能力 id 归一：只接受字符串数组，去空白、去重并保留首次出现顺序；
     * 不校验 id 是否已安装（能力包可能晚于模块配置上线）。
     */
    private static List<String> normalizeExtensions(List<String> extensions) {
        if (extensions == null) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String raw : extensions) {
            if (raw == null) {
                continue;
            }
            String value = raw.trim();
            if (!value.isEmpty()) {
                normalized.add(value);
            }
        }
        return new ArrayList<>(normalized);
    }

    /** 字符串 ID 列表 → Long 列表；非法数字按参数错误处理。 */
    private static List<Long> parseSpaceIds(List<String> spaceIds) {
        if (spaceIds == null) {
            return List.of();
        }
        List<Long> result = new java.util.ArrayList<>();
        for (String raw : spaceIds) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                result.add(Long.parseLong(raw.trim()));
            } catch (NumberFormatException e) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "非法的空间 ID: " + raw);
            }
        }
        return result;
    }

    /**
     * 样式集 ID 列表 → Long 列表：保留首次出现顺序并去重；非法 id 按参数错误处理。
     * 去重是为了避免同一模块的 styleSetIds 出现重复项（会让菜单 / 聚合重复返回同一份 tokens）。
     */
    private static List<Long> parseStyleSetIds(List<String> styleSetIds) {
        if (styleSetIds == null) {
            return List.of();
        }
        List<Long> result = new java.util.ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (String raw : styleSetIds) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            long id;
            try {
                id = Long.parseLong(raw.trim());
            } catch (NumberFormatException e) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "非法的样式集 ID: " + raw);
            }
            if (seen.add(id)) {
                result.add(id);
            }
        }
        return result;
    }

    /**
     * 决定模块的 slug：显式传了就用它（校验格式 + 唯一），否则按 code 生成 kebab。
     *
     * @param selfId 更新时传自己的 id，把自己从唯一性判定里排除
     */
    private String resolveSlug(String rawSlug, String code, Long selfId) {
        String slug = StringUtils.hasText(rawSlug)
                ? PagePathSupport.normalizeAndValidateSlug(rawSlug)
                : PagePathSupport.slugFromCode(code);
        if (slug == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "无法从 code 生成 slug，请显式指定 slug");
        }
        Long conflict = moduleMapper.selectCount(new LambdaQueryWrapper<PgModule>()
                .eq(PgModule::getSlug, slug)
                .ne(selfId != null, PgModule::getId, selfId));
        if (conflict != null && conflict > 0) {
            throw new BusinessException(ResultCode.MODULE_SLUG_DUPLICATED,
                    "模块 slug 已存在: " + slug);
        }
        return slug;
    }

    @Override
    @Transactional
    public void delete(Long id) {
        PgModule module = moduleMapper.selectById(id);
        if (module == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }
        // 模块没了，/<slug>/<path> 也就无法解析；必须同时清空该模块下页面的路径，
        // 否则会留下一批「有路径但模块已删」的死链接
        pageMapper.update(null, new LambdaUpdateWrapper<PgPage>()
                .eq(PgPage::getModuleId, id)
                .set(PgPage::getPath, null)
                .set(PgPage::getPathNorm, null));
        // 关联表物理清理；模块本身仍逻辑删除
        moduleVariableMapper.delete(new LambdaQueryWrapper<PgModuleVariable>()
                .eq(PgModuleVariable::getModuleId, id));
        moduleDataSourceMapper.delete(new LambdaQueryWrapper<PgModuleDataSource>()
                .eq(PgModuleDataSource::getModuleId, id));
        moduleDictMapper.delete(new LambdaQueryWrapper<PgModuleDict>()
                .eq(PgModuleDict::getModuleId, id));
        // 模块没了，空间上残留的 module_id 会变成指向已删模块的悬空引用；一并解绑
        materialSpaceService.setSpaceIdsForModule(id, List.of());
        moduleMapper.deleteById(id);
    }
}
