package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.common.security.UserContext;
import com.free.page.mapper.PgPageEnvMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.model.document.PageSchemaDoc;
import com.free.page.model.document.PageSchemaVersionDoc;
import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgPageEnv;
import com.free.page.model.vo.ModuleVO;
import com.free.page.model.vo.PublishedMenuModuleVO;
import com.free.page.model.vo.PublishedMenuPageVO;
import com.free.page.model.vo.PublishedMenuVO;
import com.free.page.model.entity.PgStyleSet;
import com.free.page.repository.PageSchemaRepository;
import com.free.page.repository.PageSchemaVersionRepository;
import com.free.page.service.ModuleService;
import com.free.page.service.PagePublicMenuService;
import com.free.page.util.PageEnvSupport;
import com.free.page.util.PagePathSupport;
import com.free.page.service.support.PageAggregationSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 模块页面菜单实现。
 * <p>
 * 页面可见性复用 {@code GET /api/pages/published} 的环境语义：
 * dev 读工作副本（全部未删除页面）；test / pre / prod 要求该环境有部署指针；
 * prod 额外兼容「一条指针都没有 + status=published」的旧库回落。
 * <p>
 * 菜单只读页面元信息；microAppEnabled 取自对应版本（dev=工作副本，其它=部署快照）
 * 的 {@code config.microApp.enabled}，配置缺失时返回 null，由前端决定是否尝试子应用渲染。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PagePublicMenuServiceImpl implements PagePublicMenuService {

    private static final String STATUS_PUBLISHED = "published";

    private final ModuleService moduleService;
    private final PgPageMapper pageMapper;
    private final PgPageEnvMapper pageEnvMapper;
    private final PageSchemaRepository schemaRepository;
    private final PageSchemaVersionRepository schemaVersionRepository;
    private final PageAggregationSupport aggregationSupport;

    @Override
    public PublishedMenuVO menu(String moduleSlug, String env) {
        if (!StringUtils.hasText(moduleSlug)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "moduleSlug 不能为空");
        }
        String targetEnv = PageEnvSupport.normalize(env);
        // 预览环境（dev / test / pre）要求登录；prod 匿名可读
        if (!PageEnvSupport.ENV_PROD.equals(targetEnv) && UserContext.getUserId() == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED,
                    "预览环境（" + targetEnv + "）需要登录后查看");
        }

        // 1404：模块 slug 不存在
        ModuleVO module = moduleService.getBySlug(moduleSlug.trim());
        Long moduleId = parseModuleId(module.getId());
        if (moduleId == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "模块不存在");
        }

        List<PgPage> pages = pageMapper.selectList(new LambdaQueryWrapper<PgPage>()
                .eq(PgPage::getModuleId, moduleId));
        Map<Long, List<PgPageEnv>> pointersByPage = loadPointers(pages);

        List<PgPage> visible = pages.stream()
                .filter(page -> visibleInEnv(page, targetEnv, pointersByPage.get(page.getId())))
                .sorted(menuOrder())
                .toList();
        Map<Long, Boolean> microAppEnabled = loadMicroAppEnabled(visible, targetEnv, pointersByPage);
        // 模块关联的样式集（完整 tokens，含 __mode），与 /pages/published 同源、同顺序
        List<PgStyleSet> styleSets = aggregationSupport.loadStyleSets(module);

        List<PublishedMenuPageVO> rows = new ArrayList<>();
        for (PgPage page : visible) {
            rows.add(PublishedMenuPageVO.builder()
                    .id(String.valueOf(page.getId()))
                    .name(page.getName())
                    // 用元信息里的原文（保留大小写），不要返回 path_norm
                    .path(page.getPath())
                    // 当前 pg_page 没有菜单排序字段：返回 null，前端按后端返回顺序展示
                    .sort(null)
                    .microAppEnabled(microAppEnabled.get(page.getId()))
                    .build());
        }

        return PublishedMenuVO.builder()
                .module(PublishedMenuModuleVO.builder()
                        .id(module.getId())
                        .slug(moduleSlugOf(module, moduleSlug))
                        .name(module.getName())
                        .styleSetIds(styleSetIdsOf(module))
                        .build())
                .styleSets(styleSets)
                .pages(rows)
                .build();
    }

    /** 模块 styleSetIds 转字符串数组（雪花 id 在 JSON 里按字符串传，与 styleSets[].id 对齐）。 */
    private static List<String> styleSetIdsOf(ModuleVO module) {
        if (module.getStyleSetIds() == null) {
            return List.of();
        }
        return module.getStyleSetIds().stream()
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .toList();
    }

    /** 页面所属环境的定义与 /pages/published 保持一致。 */
    private static boolean visibleInEnv(PgPage page, String env, List<PgPageEnv> pointers) {
        List<PgPageEnv> list = pointers == null ? List.of() : pointers;
        if (PageEnvSupport.ENV_DEV.equals(env)) {
            return true;
        }
        if (list.stream().anyMatch(pointer -> env.equals(pointer.getEnv()))) {
            return true;
        }
        // 兼容未执行 V4 回填的旧库：一条指针都没有 + published 视为生产已发布
        return PageEnvSupport.ENV_PROD.equals(env)
                && list.isEmpty()
                && STATUS_PUBLISHED.equals(page.getStatus());
    }

    /** 有 sort 按 sort 升序，其次 path 升序，无路径排最后；id 兜底保证稳定。 */
    private static java.util.Comparator<PgPage> menuOrder() {
        return java.util.Comparator
                .comparingInt((PgPage page) -> StringUtils.hasText(page.getPath()) ? 0 : 1)
                .thenComparing(page -> page.getPath() == null ? "" : page.getPath(),
                        String.CASE_INSENSITIVE_ORDER)
                .thenComparing(page -> page.getId() == null ? Long.MAX_VALUE : page.getId());
    }

    private Map<Long, List<PgPageEnv>> loadPointers(List<PgPage> pages) {
        Map<Long, List<PgPageEnv>> byPage = new HashMap<>();
        List<Long> ids = pages.stream().map(PgPage::getId).filter(Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return byPage;
        }
        List<PgPageEnv> pointers = pageEnvMapper.selectList(
                new LambdaQueryWrapper<PgPageEnv>().in(PgPageEnv::getPageId, ids));
        if (pointers == null) {
            return byPage;
        }
        for (PgPageEnv pointer : pointers) {
            if (pointer.getPageId() != null) {
                byPage.computeIfAbsent(pointer.getPageId(), ignored -> new ArrayList<>()).add(pointer);
            }
        }
        return byPage;
    }

    /**
     * microAppEnabled：dev 读工作副本 config.microApp.enabled；其它环境读该环境部署快照的
     * 同一路径。快照缺失 / 配置缺失 / 旧库无指针回落时返回 null（不猜 true）。
     */
    private Map<Long, Boolean> loadMicroAppEnabled(List<PgPage> pages, String env,
                                                   Map<Long, List<PgPageEnv>> pointersByPage) {
        Map<Long, Boolean> result = new HashMap<>();
        if (pages.isEmpty()) {
            return result;
        }
        if (PageEnvSupport.ENV_DEV.equals(env)) {
            List<String> pageIds = pages.stream().map(page -> String.valueOf(page.getId())).toList();
            Map<String, PageSchemaDoc> byPageId = new HashMap<>();
            List<PageSchemaDoc> docs = schemaRepository.findByPageIdIn(pageIds);
            if (docs != null) {
                for (PageSchemaDoc doc : docs) {
                    if (doc.getPageId() != null) {
                        byPageId.put(doc.getPageId(), doc);
                    }
                }
            }
            for (PgPage page : pages) {
                PageSchemaDoc doc = byPageId.get(String.valueOf(page.getId()));
                if (doc != null) {
                    result.put(page.getId(), microAppEnabled(doc.getConfig()));
                }
            }
            return result;
        }

        // 非 dev：snapshot 来自该环境的部署指针；没有指针的页面（旧库 prod 回落）microAppEnabled 留空
        Map<String, Long> pageByRef = new HashMap<>();
        for (PgPage page : pages) {
            PgPageEnv pointer = pointerOf(pointersByPage.get(page.getId()), env);
            if (pointer == null || !StringUtils.hasText(pointer.getSchemaRef())) {
                continue;
            }
            pageByRef.put(pointer.getSchemaRef(), page.getId());
        }
        if (!pageByRef.isEmpty()) {
            List<PageSchemaVersionDoc> snapshots =
                    schemaVersionRepository.findAllById(pageByRef.keySet());
            if (snapshots != null) {
                for (PageSchemaVersionDoc snapshot : snapshots) {
                    Long pageId = pageByRef.get(snapshot.getId());
                    if (pageId == null || snapshot.getSchema() == null) {
                        continue;
                    }
                    result.put(pageId, microAppEnabled(snapshot.getSchema().get("config")));
                }
            }
        }
        return result;
    }

    private static PgPageEnv pointerOf(List<PgPageEnv> pointers, String env) {
        if (pointers == null) {
            return null;
        }
        for (PgPageEnv pointer : pointers) {
            if (env.equals(pointer.getEnv())) {
                return pointer;
            }
        }
        return null;
    }

    /**
     * 页面 config.microApp.enabled → Boolean；配置缺失、enabled 不是布尔值（含字符串兼容）
     * 都返回 null，表示「不确定」，交给前端 / 子应用现有开关处理。
     */
    private static Boolean microAppEnabled(Object config) {
        if (!(config instanceof Map<?, ?> cfg)) {
            return null;
        }
        Object microApp = cfg.get("microApp");
        if (!(microApp instanceof Map<?, ?> micro)) {
            return null;
        }
        Object enabled = micro.get("enabled");
        if (enabled instanceof Boolean value) {
            return value;
        }
        if (enabled instanceof String text) {
            String normalized = text.trim();
            if ("true".equalsIgnoreCase(normalized) || "1".equals(normalized)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(normalized) || "0".equals(normalized)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static String moduleSlugOf(ModuleVO module, String requested) {
        if (StringUtils.hasText(module.getSlug())) {
            return module.getSlug();
        }
        try {
            return PagePathSupport.normalizeAndValidateSlug(requested);
        } catch (BusinessException e) {
            return requested.trim();
        }
    }

    private static Long parseModuleId(Object raw) {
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
