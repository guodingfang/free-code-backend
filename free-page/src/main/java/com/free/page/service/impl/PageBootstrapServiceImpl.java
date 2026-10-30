package com.free.page.service.impl;

import com.free.page.client.SystemSettingsClient;
import com.free.page.model.entity.PgComponentConfig;
import com.free.page.model.entity.PgStyleSet;
import com.free.page.model.vo.ModuleVO;
import com.free.page.model.vo.PageBootstrapVO;
import com.free.page.service.ComponentConfigService;
import com.free.page.service.ModuleService;
import com.free.page.service.PageBootstrapService;
import com.free.page.service.PageService;
import com.free.page.service.StyleSetService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 编辑器 bootstrap 聚合实现。
 * <p>
 * page 是唯一强依赖：取不到直接向上抛业务异常，前端回落演示页。
 * module / styleSets / componentConfigs / settings 均为弱依赖，失败时分别降级为
 * null / [] / [] / null，避免任何非页面资源阻塞编辑器打开。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PageBootstrapServiceImpl implements PageBootstrapService {

    private final PageService pageService;
    private final ModuleService moduleService;
    private final StyleSetService styleSetService;
    private final ComponentConfigService componentConfigService;
    private final SystemSettingsClient systemSettingsClient;

    @Override
    public PageBootstrapVO bootstrap(Long pageId) {
        // 强依赖：页面不存在 / schema 不存在时直接抛出，让全局异常处理返回业务失败
        Map<String, Object> page = pageService.getSchema(pageId);
        ModuleVO module = loadModule(page);
        return PageBootstrapVO.builder()
                .page(page)
                .module(module)
                .styleSets(loadStyleSets(module))
                .componentConfigs(loadComponentConfigs())
                .settings(systemSettingsClient.getSettings())
                .build();
    }

    private ModuleVO loadModule(Map<String, Object> page) {
        Object rawModuleId = page.get("moduleId");
        if (rawModuleId == null) {
            return null;
        }
        try {
            return moduleService.getByIdOrNull(Long.valueOf(rawModuleId.toString()));
        } catch (Exception e) {
            log.warn("bootstrap 读取模块失败，返回 module=null: {}", e.getMessage());
            return null;
        }
    }

    private List<PgStyleSet> loadStyleSets(ModuleVO module) {
        if (module == null || module.getStyleSetIds() == null || module.getStyleSetIds().isEmpty()) {
            return new ArrayList<>();
        }
        try {
            return styleSetService.listByIds(module.getStyleSetIds());
        } catch (Exception e) {
            log.warn("bootstrap 读取样式集失败，返回 styleSets=[]: {}", e.getMessage());
            return new ArrayList<>();
        }
    }

    private List<PgComponentConfig> loadComponentConfigs() {
        try {
            return componentConfigService.list();
        } catch (Exception e) {
            log.warn("bootstrap 读取组件配置失败，返回 componentConfigs=[]: {}", e.getMessage());
            return new ArrayList<>();
        }
    }
}
