package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.client.knowledge.KnowledgeIndexClient;
import com.free.page.client.quality.QualitySampleClient;
import com.free.page.client.system.UserNameClient;
import com.free.page.client.system.UserRoleClient;
import com.free.page.client.system.AuditClient;
import com.free.page.convert.PageConverter;
import com.free.page.mapper.PgPageEnvMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.mapper.PgPageVersionMapper;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.mapper.PgTemplateMapper;
import com.free.page.model.document.PageSchemaDoc;
import com.free.page.model.document.PageSchemaVersionDoc;
import com.free.page.model.document.TemplateSchemaDoc;
import com.free.page.model.dto.PageCreateDTO;
import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgPageEnv;
import com.free.page.model.entity.PgPageVersion;
import com.free.page.model.entity.PgModule;
import com.free.page.model.entity.PgTemplate;
import com.free.page.model.vo.PageEnvVO;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.PageVersionVO;
import com.free.page.repository.PageSchemaRepository;
import com.free.page.repository.PageSchemaVersionRepository;
import com.free.page.repository.TemplateSchemaRepository;
import com.free.page.service.PageService;
import com.free.page.service.PageAclService;
import com.free.page.service.PageVersionQueryService;
import com.free.page.util.PageEnvSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PageServiceImpl implements PageService {

    private static final String ENV_DEV = PageEnvSupport.ENV_DEV;
    private static final String ENV_TEST = PageEnvSupport.ENV_TEST;
    private static final String ENV_PRE = PageEnvSupport.ENV_PRE;
    private static final String ENV_PROD = PageEnvSupport.ENV_PROD;

    private final PgPageMapper pageMapper;
    private final PgPageVersionMapper pageVersionMapper;
    private final PgPageEnvMapper pageEnvMapper;
    private final PgModuleMapper moduleMapper;
    private final PgTemplateMapper templateMapper;
    private final PageSchemaRepository schemaRepository;
    private final PageSchemaVersionRepository schemaVersionRepository;
    private final TemplateSchemaRepository templateSchemaRepository;
    private final MongoTemplate mongoTemplate;
    private final UserNameClient userNameClient;
    private final KnowledgeIndexClient knowledgeIndexClient;
    private final QualitySampleClient qualitySampleClient;
    private final PageConverter pageConverter;
    private final PageAclService pageAclService;
    private final UserRoleClient userRoleClient;
    private final AuditClient auditClient;
    private final PageVersionQueryService pageVersionQueryService;

    @Override
    public PageResult<PageMetaVO> list(Integer page, Integer pageSize, String keyword, String status,
                                      Long moduleId, Boolean deleted) {
        Page<PgPage> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);

        Page<PgPage> result;
        if (Boolean.TRUE.equals(deleted)) {
            // 回收站：PgPage 上的 @TableLogic 会让所有内建查询强制追加 deleted = 0，
            // 用 wrapper 再拼 deleted = 1 只会得到恒空结果集，必须走自定义 SQL。
            // 分页插件会就地填充传入的 pageParam（records + total）。
            pageMapper.selectDeletedPage(pageParam, keyword, status, moduleId);
            result = pageParam;
        } else {
            LambdaQueryWrapper<PgPage> wrapper = new LambdaQueryWrapper<PgPage>()
                    .like(StringUtils.hasText(keyword), PgPage::getName, keyword)
                    .eq(StringUtils.hasText(status), PgPage::getStatus, status)
                    .eq(moduleId != null, PgPage::getModuleId, moduleId)
                    .orderByDesc(PgPage::getUpdatedAt);
            Long userId = com.free.common.security.UserContext.getUserId();
            if (userId == null || pageAclService.isAdmin()) {
                result = pageMapper.selectPage(pageParam, wrapper);
            } else {
                result = pageParam;
                pageMapper.selectVisiblePage(pageParam, keyword, status, moduleId,
                        userId, new ArrayList<>(userRoleClient.roleIds(userId)));
            }
        }

        // 批量查模块名，避免逐行查询（N+1）
        Map<Long, String> moduleNames = loadModuleNames(result.getRecords());
        // 批量解析作者现名；失败时回退 author 快照
        Map<Long, String> authorNames = loadAuthorNames(result.getRecords());
        // 各环境部署指针，列表中展示 test/pre/prod 的版本
        Map<Long, List<PageEnvVO>> envsByPage = loadPageEnvs(result.getRecords());
        List<PageMetaVO> voList = result.getRecords().stream()
                .map(pageEntity -> {
                    PageMetaVO metaVO = pageConverter.toMetaVO(pageEntity);
                    metaVO.setModuleName(moduleNames.get(pageEntity.getModuleId()));
                    metaVO.setEnvs(envsByPage.getOrDefault(pageEntity.getId(), List.of()));
                    Long authorId = pageEntity.getAuthorId();
                    String currentAuthor = authorId != null ? authorNames.get(authorId) : null;
                    if (currentAuthor != null) {
                        metaVO.setAuthor(currentAuthor);
                    }
                    return metaVO;
                })
                .collect(Collectors.toList());
        return PageResult.of(voList, result.getTotal());
    }

    @Override
    @Transactional
    public PageMetaVO create(PageCreateDTO dto, Long authorId, String author) {
        PgPage page = new PgPage();
        page.setName(dto.getName());
        page.setDescription(dto.getDescription());
        page.setAuthorId(authorId);
        page.setAuthor(author);
        page.setStatus("draft");
        page.setVersion(1);
        pageMapper.insert(page);

        // 创建空 schema 到 Mongo
        PageSchemaDoc schema = new PageSchemaDoc();
        schema.setPageId(String.valueOf(page.getId()));
        schema.setPageName(page.getName());
        schema.setElements(new ArrayList<>());
        schema.setElementsMap(new HashMap<>());
        schema.setConfig(new HashMap<>());
        schema.setApis(new HashMap<>());
        schema.setEvents(new ArrayList<>());
        schema.setVariables(new ArrayList<>());
        schema.setVersion(1);
        schema.setUpdatedAt(LocalDateTime.now());
        schemaRepository.save(schema);

        auditClient.record("PAGE_CREATE", "新建页面", "page", page.getId(), page.getName());
        return pageConverter.toMetaVO(page);
    }

    @Override
    public Map<String, Object> getSchema(Long id) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));
        if (schema == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面 Schema 不存在");
        }
        // moduleId 以 MySQL 元数据为准：setModule 只更新 pg_page，schema 里的可能是历史值
        Long moduleId = page.getModuleId();
        if (moduleId == null && StringUtils.hasText(schema.getModuleId())) {
            try {
                moduleId = Long.parseLong(schema.getModuleId());
            } catch (NumberFormatException ignored) {
                // schema 中的历史脏数据，忽略
            }
        }

        // 返回完整 schema 作为 Map
        Map<String, Object> result = new HashMap<>();
        result.put("pageId", schema.getPageId());
        result.put("pageName", schema.getPageName());
        result.put("moduleId", moduleId != null ? String.valueOf(moduleId) : null);
        result.put("config", schema.getConfig());
        result.put("events", schema.getEvents());
        result.put("apis", schema.getApis());
        result.put("variables", schema.getVariables());
        result.put("elements", schema.getElements());
        result.put("elementsMap", schema.getElementsMap());
        result.put("dicts", schema.getDicts());
        result.put("overlays", schema.getOverlays());
        result.put("styleSetIds", schema.getStyleSetIds());
        result.put("version", schema.getVersion());
        return result;
    }

    @Override
    public Map<String, Object> getPublishedSchema(Long id, String env) {
        String targetEnv = normalizeEnv(env);

        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw publishedNotFound("页面不存在或已删除: " + id);
        }

        // dev = 开发环境预览：始终返回最新保存的工作副本（未发布 / 已下线也可读），不使用部署指针
        if (ENV_DEV.equals(targetEnv)) {
            return workingCopySchema(page);
        }

        Integer resolvedVersion;
        String schemaRef;
        // 一次取出全部环境指针：既能定位目标环境，也能判断该页面是否已改用「环境部署」语义
        List<PgPageEnv> pointers = pageEnvMapper.selectList(
                new LambdaQueryWrapper<PgPageEnv>().eq(PgPageEnv::getPageId, id));
        PgPageEnv pointer = pointers.stream()
                .filter(p -> targetEnv.equals(p.getEnv()))
                .findFirst()
                .orElse(null);
        if (pointer != null) {
            resolvedVersion = pointer.getVersion();
            schemaRef = pointer.getSchemaRef();
        } else if (ENV_PROD.equals(targetEnv) && pointers.isEmpty()) {
            // 兼容未执行 V4 回填的旧库：沿用旧的「pg_page.version 即生产版本」语义。
            // 注意必须要求该页面一条指针都没有——否则「只下线 prod」后指针为空集里的 prod 缺失，
            // 回落逻辑会把已下线的生产版本复活。
            if (!"published".equals(page.getStatus())) {
                throw publishedNotFound("页面未发布: " + id + ", status=" + page.getStatus());
            }
            if (page.getVersion() == null) {
                throw publishedNotFound("页面版本号为空: " + id);
            }
            resolvedVersion = page.getVersion();
            schemaRef = null;
        } else {
            throw publishedNotFound("页面未部署到环境: pageId=" + id + ", env=" + targetEnv);
        }

        if (!StringUtils.hasText(schemaRef)) {
            PgPageVersion pageVersion = findVersion(id, resolvedVersion);
            if (pageVersion == null || !StringUtils.hasText(pageVersion.getSchemaRef())) {
                throw publishedNotFound("发布版本记录缺失: pageId=" + id + ", version=" + resolvedVersion);
            }
            schemaRef = pageVersion.getSchemaRef();
        }

        PageSchemaVersionDoc snapshot = schemaVersionRepository.findById(schemaRef).orElse(null);
        if (snapshot == null || !String.valueOf(id).equals(snapshot.getPageId())) {
            throw publishedNotFound("发布快照缺失或归属不匹配: schemaRef=" + schemaRef);
        }

        // 快照不存 pageName / moduleId，按当前 pg_page 元数据补齐（改名 / 换模块即时生效）
        Map<String, Object> source = snapshot.getSchema() != null ? snapshot.getSchema() : Map.of();
        Map<String, Object> result = new HashMap<>();
        result.put("pageId", String.valueOf(id));
        result.put("pageName", page.getName());
        result.put("moduleId", page.getModuleId() != null ? String.valueOf(page.getModuleId()) : null);
        result.put("config", withDefault(source.get("config"), new HashMap<>()));
        result.put("events", withDefault(source.get("events"), new ArrayList<>()));
        result.put("apis", withDefault(source.get("apis"), new HashMap<>()));
        result.put("variables", withDefault(source.get("variables"), new ArrayList<>()));
        result.put("elements", withDefault(source.get("elements"), new ArrayList<>()));
        result.put("elementsMap", withDefault(source.get("elementsMap"), new HashMap<>()));
        result.put("dicts", withDefault(source.get("dicts"), new HashMap<>()));
        // 快照里没有这两个键的是历史版本：overlays 给 []（前端按「没有层」处理），
        // styleSetIds 给 null（跟随模块），与存量的缺省语义一致。
        result.put("overlays", withDefault(source.get("overlays"), new ArrayList<>()));
        result.put("styleSetIds", source.get("styleSetIds"));
        result.put("version", resolvedVersion);
        return result;
    }

    /**
     * dev 环境视图：与发布快照同形，数据来自 MongoDB 工作副本。
     * <p>
     * 不校验发布状态、不要求部署指针；页面被逻辑删除时上层已返回 1100。
     */
    private Map<String, Object> workingCopySchema(PgPage page) {
        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(page.getId()));
        if (schema == null) {
            throw publishedNotFound("页面工作副本缺失: " + page.getId());
        }
        // moduleId 以 MySQL 元数据为准，缺失时才回查 schema（与 /detail 一致）
        Long moduleId = page.getModuleId();
        if (moduleId == null && StringUtils.hasText(schema.getModuleId())) {
            try {
                moduleId = Long.parseLong(schema.getModuleId());
            } catch (NumberFormatException ignored) {
                // schema 中的历史脏数据，忽略
            }
        }

        Map<String, Object> result = new HashMap<>();
        result.put("pageId", String.valueOf(page.getId()));
        result.put("pageName", page.getName());
        result.put("moduleId", moduleId != null ? String.valueOf(moduleId) : null);
        result.put("config", withDefault(schema.getConfig(), new HashMap<>()));
        result.put("events", withDefault(schema.getEvents(), new ArrayList<>()));
        result.put("apis", withDefault(schema.getApis(), new HashMap<>()));
        result.put("variables", withDefault(schema.getVariables(), new ArrayList<>()));
        result.put("elements", withDefault(schema.getElements(), new ArrayList<>()));
        result.put("elementsMap", withDefault(schema.getElementsMap(), new HashMap<>()));
        result.put("dicts", withDefault(schema.getDicts(), new HashMap<>()));
        result.put("overlays", withDefault(schema.getOverlays(), new ArrayList<>()));
        result.put("styleSetIds", schema.getStyleSetIds());
        result.put("version", schema.getVersion());
        return result;
    }

    private PgPageVersion findVersion(Long pageId, Integer version) {
        if (version == null) {
            return null;
        }
        return pageVersionMapper.selectOne(
                new LambdaQueryWrapper<PgPageVersion>()
                        .eq(PgPageVersion::getPageId, pageId)
                        .eq(PgPageVersion::getVersion, version)
                        .orderByDesc(PgPageVersion::getId)
                        .last("LIMIT 1")
        );
    }

    /**
     * 环境参数归一化：缺省 prod；只接受 dev / test / pre / prod。
     * dev 仅用于读取工作副本，写操作走 {@link PageEnvSupport#requireDeployable(String)}。
     */
    private String normalizeEnv(String env) {
        return PageEnvSupport.normalize(env);
    }

    private BusinessException publishedNotFound(String detail) {
        // 对外统一「不存在或未发布」，避免通过错误信息探测页面状态
        log.debug("公开页面不可读: {}", detail);
        return new BusinessException(ResultCode.NOT_FOUND, "页面不存在或未发布");
    }

    private Object withDefault(Object value, Object defaultValue) {
        return value != null ? value : defaultValue;
    }

    @Override
    @Transactional
    public PageMetaVO saveSchema(Long id, Map<String, Object> schemaData) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        // 更新 Mongo schema
        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));
        if (schema == null) {
            schema = new PageSchemaDoc();
            schema.setPageId(String.valueOf(id));
        }
        if (schemaData.containsKey("config")) schema.setConfig((Map<String, Object>) schemaData.get("config"));
        if (schemaData.containsKey("events")) schema.setEvents((List<Map<String, Object>>) schemaData.get("events"));
        if (schemaData.containsKey("apis")) schema.setApis((Map<String, Object>) schemaData.get("apis"));
        if (schemaData.containsKey("variables")) schema.setVariables((List<Map<String, Object>>) schemaData.get("variables"));
        if (schemaData.containsKey("elements")) schema.setElements((List<Map<String, Object>>) schemaData.get("elements"));
        if (schemaData.containsKey("elementsMap")) schema.setElementsMap((Map<String, Object>) schemaData.get("elementsMap"));
        if (schemaData.containsKey("dicts")) schema.setDicts(schemaData.get("dicts"));
        // overlays / styleSetIds 按「键缺省 = 保留旧值，null = 清空」处理：
        // 灰度期会有旧版编辑器保存时不带这两个键，若把缺省当清空，
        // 用户在新编辑器里做好的弹框层会被旧版本的一次保存全部删掉。
        if (schemaData.containsKey("overlays")) {
            schema.setOverlays(schemaData.get("overlays"));
        }
        if (schemaData.containsKey("styleSetIds")) {
            schema.setStyleSetIds(normalizeStyleSetIds(schemaData.get("styleSetIds")));
        }
        if (schemaData.containsKey("pageName")) schema.setPageName((String) schemaData.get("pageName"));
        schema.setUpdatedAt(LocalDateTime.now());
        schemaRepository.save(schema);

        // 同步更新 MySQL meta
        if (schemaData.containsKey("pageName")) {
            page.setName((String) schemaData.get("pageName"));
        }
        pageMapper.updateById(page);

        auditClient.record("PAGE_UPDATE", "保存页面", "page", id, page.getName());
        return pageConverter.toMetaVO(page);
    }

    @Override
    public void delete(Long id) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        pageMapper.deleteById(id); // 逻辑删除
        auditClient.record("PAGE_DELETE", "删除页面", "page", id, page.getName());
    }

    @Override
    @Transactional
    public PageMetaVO publish(Long id, String env, Long operatorId, String operator) {
        String targetEnv = PageEnvSupport.requireDeployable(env);
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        // 递增版本
        int newVersion = (page.getVersion() != null ? page.getVersion() : 0) + 1;
        page.setVersion(newVersion);
        page.setStatus("published");
        pageMapper.updateById(page);

        // 深拷贝当前 schema 到版本快照
        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));
        if (schema != null) {
            PageSchemaVersionDoc versionDoc = new PageSchemaVersionDoc();
            versionDoc.setPageId(String.valueOf(id));
            versionDoc.setVersion(newVersion);
            versionDoc.setSchema(cloneSchema(schema));
            versionDoc.setOperatorId(operatorId);
            versionDoc.setOperator(operator);
            versionDoc.setCreatedAt(LocalDateTime.now());
            schemaVersionRepository.save(versionDoc);

            // 写入 MySQL 版本记录
            PgPageVersion pageVersion = new PgPageVersion();
            pageVersion.setPageId(id);
            pageVersion.setVersion(newVersion);
            pageVersion.setOperatorId(operatorId);
            pageVersion.setOperator(operator);
            pageVersion.setSchemaRef(versionDoc.getId());
            pageVersionMapper.insert(pageVersion);

            // 更新工作副本版本号
            schema.setVersion(newVersion);
            schemaRepository.save(schema);

            // 发布即部署到目标环境（缺省 prod，保持原有语义）
            upsertEnvPointer(id, targetEnv, newVersion, versionDoc.getId(), operatorId, operator);

            // 事务提交后再回调知识域重建页面索引；失败 fail-open，不影响发布结果
            schedulePageIndex(id, page.getName(), page.getModuleId(), schema, newVersion);
        }

        auditClient.record("PAGE_PUBLISH", "发布页面", "page", id,
                page.getName() + " -> " + targetEnv + " v" + newVersion);
        return pageConverter.toMetaVO(page);
    }

    @Override
    @Transactional
    public PageMetaVO offline(Long id, String env) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        if (StringUtils.hasText(env)) {
            // 只下线某个环境：移除该环境指针，不影响其它环境
            pageEnvMapper.delete(new LambdaQueryWrapper<PgPageEnv>()
                    .eq(PgPageEnv::getPageId, id)
                    .eq(PgPageEnv::getEnv, PageEnvSupport.requireDeployable(env)));
            // 若已没有任何环境在部署该页面，把汇总状态也置为 offline，
            // 否则旧的 prod 回落语义（status=published）会把刚下线的版本重新暴露出去
            Long remaining = pageEnvMapper.selectCount(
                    new LambdaQueryWrapper<PgPageEnv>().eq(PgPageEnv::getPageId, id));
            if (remaining == null || remaining == 0) {
                page.setStatus("offline");
                pageMapper.updateById(page);
            }
        } else {
            // 全部下线：移除所有环境指针并改页面状态（与旧行为一致）
            pageEnvMapper.delete(new LambdaQueryWrapper<PgPageEnv>()
                    .eq(PgPageEnv::getPageId, id));
            page.setStatus("offline");
            pageMapper.updateById(page);
        }
        return pageConverter.toMetaVO(page);
    }

    @Override
    @Transactional
    public PageEnvVO deploy(Long id, Integer version, String env, Long operatorId, String operator) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        String targetEnv = PageEnvSupport.requireDeployable(env);

        PgPageVersion versionRecord = findVersion(id, version);
        if (versionRecord == null || !StringUtils.hasText(versionRecord.getSchemaRef())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "版本快照不存在");
        }
        PageSchemaVersionDoc snapshot = schemaVersionRepository.findById(versionRecord.getSchemaRef()).orElse(null);
        if (snapshot == null || !String.valueOf(id).equals(snapshot.getPageId())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "版本快照不存在");
        }

        PgPageEnv pointer = upsertEnvPointer(id, targetEnv, version, versionRecord.getSchemaRef(), operatorId, operator);
        return pageConverter.toEnvVO(pointer);
    }

    /**
     * 事务提交后再回调知识域与质量域，避免在数据库事务里发 HTTP，也避免事务回滚后留下错误索引。
     * <p>
     * 两个回调平行、互不阻塞、都 fail-open：发布这件事已经发生，
     * 消费方各自去处理；谁失败都不该让发布回滚。
     */
    private void schedulePageIndex(Long pageId, String pageName, Long moduleId,
                                   PageSchemaDoc schema, Integer version) {
        Runnable callback = () -> {
            knowledgeIndexClient.indexPage(pageId, pageName, moduleId, schema, version);
            // 发布是比 adoption 更强的信号：adoption 只说明"我保存了"，
            // 发布说明"我认可它上线"——飞轮筛样本时优先用发布过的。
            qualitySampleClient.markPublished(pageId);
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    callback.run();
                }
            });
        } else {
            callback.run();
        }
    }

    /**
     * 把页面在指定环境的指针指向某个版本；不存在则创建，存在则更新。
     */
    private PgPageEnv upsertEnvPointer(Long pageId, String env, Integer version, String schemaRef,
                                       Long operatorId, String operator) {
        PgPageEnv pointer = pageEnvMapper.selectOne(new LambdaQueryWrapper<PgPageEnv>()
                .eq(PgPageEnv::getPageId, pageId)
                .eq(PgPageEnv::getEnv, env)
                .last("LIMIT 1"));
        LocalDateTime now = LocalDateTime.now();
        if (pointer == null) {
            pointer = new PgPageEnv();
            pointer.setPageId(pageId);
            pointer.setEnv(env);
            pointer.setVersion(version);
            pointer.setSchemaRef(schemaRef);
            pointer.setOperatorId(operatorId);
            pointer.setOperator(operator);
            pointer.setDeployedAt(now);
            pageEnvMapper.insert(pointer);
        } else {
            pointer.setVersion(version);
            pointer.setSchemaRef(schemaRef);
            pointer.setOperatorId(operatorId);
            pointer.setOperator(operator);
            pointer.setDeployedAt(now);
            pageEnvMapper.updateById(pointer);
        }
        return pointer;
    }

    @Override
    public PageMetaVO restore(Long id) {
        // selectById 会被 @TableLogic 追加 deleted = 0，永远查不到回收站里的页面，
        // 必须用自定义 SQL 定位
        PgPage page = pageMapper.selectByIdIncludeDeleted(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        if (!Integer.valueOf(1).equals(page.getDeleted())) {
            // 不在回收站里，幂等返回
            return pageConverter.toMetaVO(page);
        }
        // updateById 同样带 deleted = 0 条件，对已删除行影响 0 行且不抛异常，
        // 因此用自定义 UPDATE 并校验影响行数
        int affected = pageMapper.restoreById(id);
        if (affected == 0) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在或已被恢复");
        }
        page.setDeleted(0);
        return pageConverter.toMetaVO(page);
    }

    @Override
    @Transactional
    public Map<String, Object> rollback(Long id, Integer version) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        // 从版本快照恢复
        List<PageSchemaVersionDoc> versions = schemaVersionRepository.findByPageIdOrderByVersionDesc(String.valueOf(id));
        PageSchemaVersionDoc target = versions.stream()
                .filter(v -> version.equals(v.getVersion()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "版本快照不存在"));

        // 覆写工作副本
        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));
        if (schema == null) {
            schema = new PageSchemaDoc();
            schema.setPageId(String.valueOf(id));
        }
        Map<String, Object> snapshot = target.getSchema();
        schema.setConfig((Map<String, Object>) snapshot.getOrDefault("config", new HashMap<>()));
        schema.setEvents((List<Map<String, Object>>) snapshot.getOrDefault("events", new ArrayList<>()));
        schema.setApis((Map<String, Object>) snapshot.getOrDefault("apis", new HashMap<>()));
        schema.setVariables((List<Map<String, Object>>) snapshot.getOrDefault("variables", new ArrayList<>()));
        schema.setElements((List<Map<String, Object>>) snapshot.getOrDefault("elements", new ArrayList<>()));
        schema.setElementsMap((Map<String, Object>) snapshot.getOrDefault("elementsMap", new HashMap<>()));
        schema.setDicts(snapshot.get("dicts"));
        // 回滚按快照恢复：旧快照里没有这两个键时，overlays 置空（层随旧版本消失，符合预期），
        // styleSetIds 置 null（跟随模块）。
        schema.setOverlays(snapshot.get("overlays") != null
                ? deepCopy(snapshot.get("overlays")) : new ArrayList<>());
        schema.setStyleSetIds(normalizeStyleSetIds(snapshot.get("styleSetIds")));
        schema.setUpdatedAt(LocalDateTime.now());
        schemaRepository.save(schema);

        return getSchema(id);
    }

    @Override
    @Transactional
    public PageMetaVO copy(Long id, String name, Long authorId, String author) {
        PgPage source = pageMapper.selectById(id);
        if (source == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        // 复制 meta
        PgPage newPage = new PgPage();
        newPage.setName(name != null ? name : source.getName() + " - 副本");
        newPage.setDescription(source.getDescription());
        newPage.setAuthorId(authorId);
        newPage.setAuthor(author);
        newPage.setStatus("draft");
        newPage.setVersion(1);
        newPage.setModuleId(source.getModuleId());
        pageMapper.insert(newPage);

        // 复制 schema
        PageSchemaDoc sourceSchema = schemaRepository.findByPageId(String.valueOf(id));
        if (sourceSchema != null) {
            PageSchemaDoc newSchema = new PageSchemaDoc();
            newSchema.setPageId(String.valueOf(newPage.getId()));
            newSchema.setPageName(newPage.getName());
            newSchema.setModuleId(sourceSchema.getModuleId());
            newSchema.setConfig(cloneMap(sourceSchema.getConfig()));
            newSchema.setEvents(cloneList(sourceSchema.getEvents()));
            newSchema.setApis(cloneMap(sourceSchema.getApis()));
            newSchema.setVariables(cloneList(sourceSchema.getVariables()));
            newSchema.setElements(cloneList(sourceSchema.getElements()));
            newSchema.setElementsMap(cloneMap(sourceSchema.getElementsMap()));
            newSchema.setDicts(sourceSchema.getDicts());
            // 副本必须带走弹框层与页面级样式集，否则复制出来的页面等于少了半个功能
            newSchema.setOverlays(deepCopy(sourceSchema.getOverlays()));
            newSchema.setStyleSetIds(sourceSchema.getStyleSetIds() == null
                    ? null : new ArrayList<>(sourceSchema.getStyleSetIds()));
            newSchema.setVersion(1);
            newSchema.setUpdatedAt(LocalDateTime.now());
            schemaRepository.save(newSchema);
        }

        return pageConverter.toMetaVO(newPage);
    }

    @Override
    @Transactional
    public Map<String, Object> saveAsTemplate(Long id, String name, String description,
                                              Long authorId, String author) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }

        PageSchemaDoc schema = schemaRepository.findByPageId(String.valueOf(id));

        // 先落 MySQL 模板元数据：模板列表(TemplateServiceImpl.list)读的是 pg_template，
        // 只写 Mongo 的话模板永远不会出现在列表里，也就无法被 getById / createPage 使用
        PgTemplate template = new PgTemplate();
        template.setName(StringUtils.hasText(name) ? name : page.getName());
        template.setDescription(description);
        template.setAuthorId(authorId);
        template.setAuthor(author);
        templateMapper.insert(template);

        // 再写 Mongo schema。templateId 必须指向模板 id，此前误写成页面 id，
        // 导致 findByTemplateId 永远匹配不到
        TemplateSchemaDoc templateSchema = new TemplateSchemaDoc();
        templateSchema.setTemplateId(String.valueOf(template.getId()));
        templateSchema.setSchema(schema != null ? cloneSchema(schema) : new HashMap<>());
        templateSchemaRepository.save(templateSchema);

        // 回填 Mongo 文档 id，删模板时依赖它清理
        template.setSchemaRef(templateSchema.getId());
        templateMapper.updateById(template);

        Map<String, Object> result = new HashMap<>();
        result.put("templateId", String.valueOf(template.getId()));
        result.put("name", template.getName());
        result.put("description", template.getDescription());
        result.put("author", template.getAuthor());
        result.put("schemaRef", templateSchema.getId());
        return result;
    }

    @Override
    public PageMetaVO setModule(Long id, Long moduleId) {
        PgPage page = pageMapper.selectById(id);
        if (page == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "页面不存在");
        }
        page.setModuleId(moduleId);
        pageMapper.updateById(page);
        return pageConverter.toMetaVO(page);
    }

    @Override
    public List<PageVersionVO> versions(Long id) {
        return pageVersionQueryService.versions(id);
    }

    /**
     * 批量查询页面所属模块名称。
     */
    private Map<Long, String> loadModuleNames(List<PgPage> pages) {
        Set<Long> moduleIds = pages.stream()
                .map(PgPage::getModuleId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (moduleIds.isEmpty()) {
            return new HashMap<>();
        }
        Map<Long, String> names = new HashMap<>();
        for (PgModule module : moduleMapper.selectBatchIds(moduleIds)) {
            names.put(module.getId(), module.getName());
        }
        return names;
    }

    /**
     * 批量解析作者的当前用户名；查不到（用户已删/服务异常）时由调用方回退到 author 快照。
     */
    private Map<Long, String> loadAuthorNames(List<PgPage> pages) {
        Set<Long> authorIds = pages.stream()
                .map(PgPage::getAuthorId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return userNameClient.resolveNames(authorIds);
    }

    /**
     * 批量查询页面的环境部署指针，按 test → pre → prod 排序后按 pageId 分组。
     * 一次 in 查询，避免列表逐页查询（N+1）。
     */
    private Map<Long, List<PageEnvVO>> loadPageEnvs(List<PgPage> pages) {
        Set<Long> pageIds = pages.stream()
                .map(PgPage::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (pageIds.isEmpty()) {
            return Map.of();
        }
        List<PgPageEnv> pointers = pageEnvMapper.selectList(
                new LambdaQueryWrapper<PgPageEnv>().in(PgPageEnv::getPageId, pageIds));
        // selectList 返回顺序不保证；固定展示顺序，未知环境放最后
        pointers.sort(Comparator.comparingInt(pointer -> envRank(pointer.getEnv())));
        return pointers.stream().collect(Collectors.groupingBy(
                PgPageEnv::getPageId,
                Collectors.mapping(pageConverter::toEnvVO, Collectors.toList())));
    }

    private int envRank(String env) {
        return switch (env) {
            case ENV_TEST -> 0;
            case ENV_PRE -> 1;
            case ENV_PROD -> 2;
            default -> 3;
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> cloneSchema(PageSchemaDoc schema) {
        Map<String, Object> clone = new HashMap<>();
        clone.put("config", cloneMap(schema.getConfig()));
        clone.put("events", cloneList(schema.getEvents()));
        clone.put("apis", cloneMap(schema.getApis()));
        clone.put("variables", cloneList(schema.getVariables()));
        clone.put("elements", cloneList(schema.getElements()));
        clone.put("elementsMap", cloneMap(schema.getElementsMap()));
        clone.put("dicts", schema.getDicts());
        // overlays 可能嵌套很深，必须深拷贝：否则快照与工作副本共享同一份列表，
        // 改工作副本会连带改掉已发布的环境。
        clone.put("overlays", deepCopy(schema.getOverlays()));
        clone.put("styleSetIds", schema.getStyleSetIds() == null
                ? null : new ArrayList<>(schema.getStyleSetIds()));
        return clone;
    }

    /**
     * 结构化深拷贝：只处理 Map / List / 标量，够用且不引入序列化开销。
     * <p>
     * 发布快照、复制页面、回滚都会用到它——若按引用持有 {@code overlays}，
     * 之后改工作副本会连带改掉已经发布的环境。
     */
    private Object deepCopy(Object source) {
        if (source instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, value) -> copy.put(String.valueOf(key), deepCopy(value)));
            return copy;
        }
        if (source instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(item -> copy.add(deepCopy(item)));
            return copy;
        }
        return source;
    }

    /**
     * 页面级样式集归一：统一成 {@code List<String>}，并保留「null 与 [] 不同」的语义。
     * <p>
     * 前端有可能传数字 id，这里统一字符串化；无法识别的内容按 null（跟随模块）处理，
     * 不抛异常——保存接口不该因为一个样式集 id 的格式把整份 schema 拒绝掉。
     */
    private List<String> normalizeStyleSetIds(Object raw) {
        if (!(raw instanceof List<?> items)) {
            return null;
        }
        List<String> ids = new ArrayList<>();
        for (Object item : items) {
            if (item == null) {
                continue;
            }
            String value = String.valueOf(item).trim();
            if (!value.isEmpty()) {
                ids.add(value);
            }
        }
        return ids;
    }

    private Map<String, Object> cloneMap(Map<String, Object> source) {
        return source != null ? new HashMap<>(source) : new HashMap<>();
    }

    private List<Map<String, Object>> cloneList(List<Map<String, Object>> source) {
        return source != null ? new ArrayList<>(source) : new ArrayList<>();
    }
}
