package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.page.convert.DataSourceConverter;
import com.free.page.convert.DictConverter;
import com.free.page.convert.ModuleConverter;
import com.free.page.convert.VariableConverter;
import com.free.page.mapper.PgDataSourceMapper;
import com.free.page.mapper.PgDictMapper;
import com.free.page.mapper.PgModuleDataSourceMapper;
import com.free.page.mapper.PgModuleDictMapper;
import com.free.page.mapper.PgModuleVariableMapper;
import com.free.page.mapper.PgVariableMapper;
import com.free.page.model.entity.PgDataSource;
import com.free.page.model.entity.PgModuleDataSource;
import com.free.page.model.entity.PgModuleDict;
import com.free.page.model.entity.PgModuleVariable;
import com.free.page.model.entity.PgStyleSet;
import com.free.page.model.entity.PgVariable;
import com.free.page.model.vo.ModuleVO;
import com.free.page.model.vo.PublicDataSourceVO;
import com.free.page.model.vo.PublicDictVO;
import com.free.page.model.vo.PublicModuleVO;
import com.free.page.model.vo.PublicVariableVO;
import com.free.page.model.vo.PublishedPageVO;
import com.free.page.service.PagePublicService;
import com.free.page.service.PageService;
import com.free.page.service.ModuleService;
import com.free.page.service.support.PageAggregationSupport;
import com.free.page.util.PageEnvSupport;
import com.free.page.util.PagePathSupport;
import com.free.page.util.PublicPayloadSanitizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 已发布页面匿名聚合实现。
 * <p>
 * 强依赖只有发布快照；模块、样式集、字典、变量、数据源全部为弱依赖，
 * 任何一项失败都降级为空，保证外部渲染至少能拿到页面本身。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PagePublicServiceImpl implements PagePublicService {

    private final PageService pageService;
    private final ModuleService moduleService;
    private final PageAggregationSupport aggregationSupport;
    private final PgModuleDictMapper moduleDictMapper;
    private final PgModuleVariableMapper moduleVariableMapper;
    private final PgModuleDataSourceMapper moduleDataSourceMapper;
    private final PgDictMapper dictMapper;
    private final PgVariableMapper variableMapper;
    private final PgDataSourceMapper dataSourceMapper;
    private final DictConverter dictConverter;
    private final VariableConverter variableConverter;
    private final DataSourceConverter dataSourceConverter;
    private final ModuleConverter moduleConverter;

    @Override
    public PublishedPageVO published(Long pageId, String env) {
        return assemble(pageId, env);
    }

    @Override
    public PublishedPageVO publishedByPath(String moduleSlug, String path, String env) {
        if (!StringUtils.hasText(moduleSlug) || !StringUtils.hasText(path)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "moduleSlug 与 path 都必须提供");
        }
        // 1404：模块段不存在
        ModuleVO module = moduleService.getBySlug(moduleSlug);
        Long moduleId = parseModuleId(module.getId());
        String pathNorm = PagePathSupport.normalizeAndValidate(path);
        // 1405：该模块下没有这个路径
        Long pageId = pageService.findPageIdByPath(moduleId, pathNorm);
        return assemble(pageId, env);
    }

    private PublishedPageVO assemble(Long pageId, String env) {
        // 强依赖：dev 读工作副本；其它环境未部署到该环境 / 快照缺失时直接抛 1100，绝不回落到工作副本
        Map<String, Object> page = pageService.getPublishedSchema(pageId, env);
        String targetEnv = PageEnvSupport.normalize(env);
        ModuleVO module = aggregationSupport.loadModule(page);
        List<PgStyleSet> styleSets = aggregationSupport.loadStyleSetsForPage(module,
                pageStyleSetIds(page));

        List<PublicDictVO> dicts;
        List<PublicVariableVO> variables;
        List<PublicDataSourceVO> dataSources;
        // dev 是本地联调 / 预览环境：不做敏感键脱敏，字面量 token 也原样下发
        boolean redactSensitiveKeys = !PageEnvSupport.isDev(targetEnv);
        Long moduleId = module != null ? parseModuleId(page.get("moduleId")) : null;
        if (moduleId == null) {
            // 未关联模块 / 模块已删除：不查资源，避免误返回全局资源
            dicts = new ArrayList<>();
            variables = new ArrayList<>();
            dataSources = new ArrayList<>();
        } else {
            dicts = loadSafely("字典", () -> loadDicts(moduleId));
            variables = loadSafely("变量", () -> loadVariables(moduleId));
            dataSources = loadSafely("数据源", () -> loadDataSources(moduleId, targetEnv, redactSensitiveKeys));
        }

        return PublishedPageVO.builder()
                .page(page)
                .module(toPublicModule(module, targetEnv, redactSensitiveKeys))
                .styleSets(styleSets)
                .dicts(dicts)
                .variables(variables)
                .dataSources(dataSources)
                .build();
    }

    /**
     * 从页面 schema 取出页面级样式集 id。
     * <p>
     * {@code null} / 缺省 = 跟随模块（返回 null，聚合时不额外补），{@code []} = 显式不使用。
     * 两者都不是「加载全部」，所以这里必须保留 null 与空列表的区别。
     */
    private List<String> pageStyleSetIds(Map<String, Object> page) {
        Object raw = page == null ? null : page.get("styleSetIds");
        if (!(raw instanceof List<?> items)) {
            return null;
        }
        List<String> ids = new ArrayList<>();
        for (Object item : items) {
            if (item != null) {
                ids.add(String.valueOf(item));
            }
        }
        return ids;
    }

    private List<PublicDictVO> loadDicts(Long moduleId) {
        List<Long> ids = moduleDictMapper.selectList(
                        new LambdaQueryWrapper<PgModuleDict>().eq(PgModuleDict::getModuleId, moduleId))
                .stream()
                .map(PgModuleDict::getDictId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return new ArrayList<>();
        }
        // selectBatchIds 自动过滤逻辑删除的字典
        return dictMapper.selectBatchIds(ids).stream()
                .sorted(Comparator.comparing(dict -> dict.getDictType() != null ? dict.getDictType() : ""))
                .map(dictConverter::toPublicVO)
                .toList();
    }

    private List<PublicVariableVO> loadVariables(Long moduleId) {
        List<Long> ids = moduleVariableMapper.selectList(
                        new LambdaQueryWrapper<PgModuleVariable>().eq(PgModuleVariable::getModuleId, moduleId))
                .stream()
                .map(PgModuleVariable::getVariableId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return new ArrayList<>();
        }
        return variableMapper.selectBatchIds(ids).stream()
                .filter(PagePublicServiceImpl::isEnabled)
                .sorted(Comparator.comparing(variable -> variable.getCode() != null ? variable.getCode() : ""))
                .map(variableConverter::toPublicVO)
                .toList();
    }

    private List<PublicDataSourceVO> loadDataSources(Long moduleId, String env, boolean redactSensitiveKeys) {
        List<Long> ids = moduleDataSourceMapper.selectList(
                        new LambdaQueryWrapper<PgModuleDataSource>()
                                .eq(PgModuleDataSource::getModuleId, moduleId))
                .stream()
                .map(PgModuleDataSource::getDataSourceId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return new ArrayList<>();
        }
        return dataSourceMapper.selectBatchIds(ids).stream()
                .filter(PagePublicServiceImpl::isEnabled)
                .sorted(Comparator.comparing(source -> source.getCode() != null ? source.getCode() : ""))
                .map(source -> {
                    PublicDataSourceVO vo = dataSourceConverter.toPublicVO(source);
                    // 只对 headers / interceptors 做敏感键脱敏；dev 不脱敏
                    vo.setHeaders(PublicPayloadSanitizer.sanitizeMap(source.getHeaders(), redactSensitiveKeys));
                    // 按当前环境解析 valueByEnv，只下发当前环境的拦截器配置
                    vo.setInterceptors(PublicPayloadSanitizer.sanitize(
                            PageEnvSupport.resolveInterceptors(source.getInterceptors(), env), redactSensitiveKeys));
                    return vo;
                })
                .toList();
    }

    private PublicModuleVO toPublicModule(ModuleVO module, String env, boolean redactSensitiveKeys) {
        if (module == null) {
            return null;
        }
        PublicModuleVO vo = moduleConverter.toPublicVO(module);
        // envs 只下发当前环境的配置对象（缺失为 {}），不再暴露其它环境
        vo.setEnvs(PublicPayloadSanitizer.sanitizeMap(
                PageEnvSupport.resolveEnvConfig(module.getEnvs(), env), redactSensitiveKeys));
        // interceptors 按当前环境解析 valueByEnv，所有条目原样保留
        vo.setInterceptors(PublicPayloadSanitizer.sanitize(
                PageEnvSupport.resolveInterceptors(module.getInterceptors(), env), redactSensitiveKeys));
        return vo;
    }

    private <T> List<T> loadSafely(String resourceName, Supplier<List<T>> supplier) {
        try {
            return supplier.get();
        } catch (Exception e) {
            log.warn("公开页面读取{}失败，降级为 []: {}", resourceName, e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * status 为空视为启用；仅 status=0 视为停用。
     */
    private static boolean isEnabled(PgVariable variable) {
        return variable.getStatus() == null || variable.getStatus() == 1;
    }

    private static boolean isEnabled(PgDataSource dataSource) {
        return dataSource.getStatus() == null || dataSource.getStatus() == 1;
    }

    private Long parseModuleId(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Long.valueOf(raw.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
