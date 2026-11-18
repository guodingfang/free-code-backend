package com.free.page.service.support;

import com.free.page.model.entity.PgStyleSet;
import com.free.page.model.vo.ModuleVO;
import com.free.page.service.ModuleService;
import com.free.page.service.StyleSetService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 页面聚合读接口的公共装配逻辑。
 * <p>
 * 编辑器 bootstrap 与匿名公开接口都需要「按页面 moduleId 取模块 + 按模块 styleSetIds 取样式集」，
 * 抽出来避免两份实现漂移。二者语义一致：弱依赖，失败时分别降级为 null / []。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PageAggregationSupport {

    private final ModuleService moduleService;
    private final StyleSetService styleSetService;

    /**
     * 从页面 schema Map 的 moduleId 字段解析归属模块。
     * 未关联模块或读取失败时返回 null，不向上抛异常。
     */
    public ModuleVO loadModule(Map<String, Object> page) {
        Object rawModuleId = page.get("moduleId");
        if (rawModuleId == null) {
            return null;
        }
        try {
            return moduleService.getByIdOrNull(Long.valueOf(rawModuleId.toString()));
        } catch (Exception e) {
            log.warn("聚合读取模块失败，返回 module=null: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 按模块的 styleSetIds 顺序批量查询样式集；模块为空或读取失败时返回空列表。
     */
    public List<PgStyleSet> loadStyleSets(ModuleVO module) {
        if (module == null || module.getStyleSetIds() == null || module.getStyleSetIds().isEmpty()) {
            return new ArrayList<>();
        }
        try {
            return styleSetService.listByIds(module.getStyleSetIds());
        } catch (Exception e) {
            log.warn("聚合读取样式集失败，返回 styleSets=[]: {}", e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * 模块样式集 ∪ 页面级 {@code styleSetIds}，按 id 去重。
     * <p>
     * 页面级选择是发布快照的一部分，而模块样式集是实时数据、不随发布冻结：模块后来移除了某个
     * 样式集，页面仍然引用它，渲染器就找不到、静默回落到默认主题。这里把页面引用的一并带回，
     * 只加数据，不改变 {@code module.styleSetIds}（模块配置仍只反映模块自身）。
     */
    public List<PgStyleSet> loadStyleSetsForPage(ModuleVO module, List<String> pageStyleSetIds) {
        List<PgStyleSet> merged = new ArrayList<>(loadStyleSets(module));
        if (pageStyleSetIds == null || pageStyleSetIds.isEmpty()) {
            return merged;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (PgStyleSet styleSet : merged) {
            if (styleSet.getId() != null) {
                seen.add(String.valueOf(styleSet.getId()));
            }
        }
        List<Long> missing = new ArrayList<>();
        for (String id : pageStyleSetIds) {
            if (id == null || !seen.add(id)) {
                continue;
            }
            try {
                missing.add(Long.valueOf(id.trim()));
            } catch (NumberFormatException ignored) {
                // 非法 id 直接跳过：聚合读不能因为一条脏数据整份失败
                log.warn("页面级样式集 id 非法，已跳过: {}", id);
            }
        }
        if (missing.isEmpty()) {
            return merged;
        }
        try {
            merged.addAll(styleSetService.listByIds(missing));
        } catch (Exception e) {
            log.warn("聚合读取页面级样式集失败，仅返回模块样式集: {}", e.getMessage());
        }
        return merged;
    }
}
