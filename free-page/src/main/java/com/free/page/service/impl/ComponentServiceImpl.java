package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.page.client.system.UserNameClient;
import com.free.page.mapper.PgComponentMapper;
import com.free.page.model.document.ComponentContentDoc;
import com.free.page.model.document.ComponentSchemaDoc;
import com.free.page.model.dto.ComponentCreateDTO;
import com.free.page.model.dto.ComponentImportDTO;
import com.free.page.model.dto.ComponentImportItemDTO;
import com.free.page.model.entity.PgComponent;
import com.free.page.model.vo.ComponentCatalogVO;
import com.free.page.model.vo.ComponentImportResultVO;
import com.free.page.repository.ComponentContentRepository;
import com.free.page.repository.ComponentSchemaRepository;
import com.free.page.service.ComponentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ComponentServiceImpl implements ComponentService {

    /** system / business：描述符存 Mongo，不存组合结构 */
    private static final Set<String> SCHEMA_TYPES = Set.of("system", "business");
    private static final String TYPE_COMPOSITE = "composite";
    /** childTypes 哨兵：明确声明「不允许任何子组件」 */
    private static final String CHILD_NONE = "__none__";
    /** 运行期结构节点，pg_component 没有对应行，但允许出现在 childTypes 白名单里 */
    private static final String STRUCTURAL_TAB = "Tab";

    private final PgComponentMapper mapper;
    private final ComponentContentRepository contentRepository;
    private final ComponentSchemaRepository schemaRepository;
    private final UserNameClient userNameClient;

    @Override
    public PageResult<PgComponent> list(Integer page, Integer pageSize, String keyword, String type,
                                        String groupName, String status, Integer includeContent,
                                        Integer includeSchema) {
        Page<PgComponent> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);
        Integer statusCode = resolveStatus(status);
        // type 支持 system / composite / business；不传则返回全部类别
        String typeCode = type == null || type.isBlank() ? null : normalizeType(type);
        String groupCode = groupName == null || groupName.isBlank() ? null : groupName.trim();
        LambdaQueryWrapper<PgComponent> wrapper = new LambdaQueryWrapper<PgComponent>()
                .like(keyword != null && !keyword.isEmpty(), PgComponent::getName, keyword)
                .eq(typeCode != null, PgComponent::getType, typeCode)
                .eq(groupCode != null, PgComponent::getGroupName, groupCode)
                .eq(statusCode != null, PgComponent::getStatus, statusCode);
        if ("system".equals(typeCode)) {
            // 系统组件按目录顺序展示；同秒批量导入时 updatedAt 相同，必须用 sort + id 才能稳定分页
            wrapper.orderByAsc(PgComponent::getSort).orderByAsc(PgComponent::getId);
        } else {
            wrapper.orderByDesc(PgComponent::getUpdatedAt).orderByDesc(PgComponent::getId);
        }
        Page<PgComponent> result = mapper.selectPage(pageParam, wrapper);
        if (includeContent != null && includeContent > 0) {
            fillContent(result.getRecords());
        }
        if (includeSchema != null && includeSchema > 0) {
            fillSchema(result.getRecords());
        }
        // 批量解析作者现名；查不到时保留 author 快照
        Map<Long, String> authorNames = loadAuthorNames(result.getRecords());
        result.getRecords().forEach(component -> {
            Long authorId = component.getAuthorId();
            String currentAuthor = authorId != null ? authorNames.get(authorId) : null;
            if (currentAuthor != null) {
                component.setAuthor(currentAuthor);
            }
        });
        return PageResult.of(result.getRecords(), result.getTotal());
    }

    @Override
    public List<ComponentCatalogVO> catalog(Long moduleId, Integer withSchema) {
        // moduleId 是契约预留：V6 起组件不再挂在模块下，传了也不过滤
        List<PgComponent> components = mapper.selectList(
                new LambdaQueryWrapper<PgComponent>()
                        .eq(PgComponent::getStatus, 1)
                        .orderByAsc(PgComponent::getGroupName)
                        .orderByAsc(PgComponent::getSort)
                        .orderByAsc(PgComponent::getCode));
        if (withSchema != null && withSchema > 0) {
            fillSchema(components);
        }
        return components.stream()
                .map(component -> ComponentCatalogVO.builder()
                        .type(component.getCode())
                        .name(component.getName())
                        .group(component.getGroupName())
                        .source(component.getType())
                        .desc(component.getDescription())
                        .childTypes(component.getChildTypes() == null
                                ? List.of() : component.getChildTypes())
                        .schema(component.getSchema())
                        .build())
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public PgComponent create(ComponentCreateDTO dto, Long authorId, String author) {
        // code 在未删除记录中唯一（DB 侧另有函数唯一索引兜底）
        Long existing = mapper.selectCount(
                new LambdaQueryWrapper<PgComponent>().eq(PgComponent::getCode, dto.getCode()));
        if (existing != null && existing > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "组件编码已存在: " + dto.getCode());
        }

        PgComponent entity = new PgComponent();
        copyFromDTO(entity, dto);
        // 通过资产接口创建的组件默认是自定义（组合）组件，不是系统组件
        if (entity.getType() == null) entity.setType(TYPE_COMPOSITE);
        validatePayload(entity.getType(), dto.getSchema(), dto.getContent(), true);
        List<String> childTypes = normalizeChildTypes(dto.getChildTypes());
        validateChildTypes(childTypes, Set.of(codeOf(dto.getCode())));
        entity.setChildTypes(childTypes);
        entity.setAuthorId(authorId);
        entity.setAuthor(author);
        mapper.insert(entity);

        // Mongo 文档依赖 MySQL 雪花 ID，因此放在 insert 之后
        if (dto.getSchema() != null) {
            ComponentSchemaDoc doc = saveSchema(entity.getId(), dto.getSchema());
            entity.setSchemaRef(doc.getId());
            entity.setSchema(doc.getSchema());
            mapper.updateById(entity);
        }
        if (dto.getContent() != null) {
            ComponentContentDoc doc = saveContent(entity.getId(), dto.getContent());
            entity.setContentRef(doc.getId());
            entity.setContent(doc.getContent());
            mapper.updateById(entity);
        }
        return entity;
    }

    @Override
    @Transactional
    public ComponentImportResultVO importComponents(ComponentImportDTO dto, Long authorId, String author) {
        List<ComponentImportItemDTO> items = dto.getItems();

        // 批次内 code 先去重校验；trim 后作为 upsert 键
        Set<String> codes = new LinkedHashSet<>();
        for (int i = 0; i < items.size(); i++) {
            String code = items.get(i).getCode().trim();
            if (!codes.add(code)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "第 " + (i + 1) + " 项组件编码重复: " + code);
            }
        }

        // 一次查出现有组件，避免逐项 select
        Map<String, PgComponent> existingByCode = mapper.selectList(
                        new LambdaQueryWrapper<PgComponent>().in(PgComponent::getCode, codes))
                .stream()
                .collect(Collectors.toMap(PgComponent::getCode, component -> component, (a, b) -> a));

        int created = 0;
        int updated = 0;
        List<ComponentImportResultVO.Item> results = new ArrayList<>(items.size());
        // 批量内的新组件可能互相引用，校验时要把本批所有 code 都算作已存在
        Set<String> batchKnownCodes = new LinkedHashSet<>(codes);
        for (int i = 0; i < items.size(); i++) {
            ComponentImportItemDTO item = items.get(i);
            String code = item.getCode().trim();
            PgComponent entity = existingByCode.get(code);
            boolean creating = entity == null;
            // 缺省：新建按 composite（自定义组件），更新则保留原类别
            String type = item.getType() == null || item.getType().isBlank()
                    ? (creating ? TYPE_COMPOSITE : entity.getType())
                    : normalizeType(item.getType());

            if (creating) {
                entity = new PgComponent();
                entity.setCode(code);
                entity.setAuthorId(authorId);
                entity.setAuthor(author);
                Integer status = resolveItemStatus(item.getStatus(), item.getDisabled());
                entity.setStatus(status != null ? status : 1);
            } else {
                // composite 与 system/business 的内容形态不同，不做隐式迁移
                if (isStructured(entity.getType()) != isStructured(type)) {
                    throw new BusinessException(ResultCode.PARAM_ERROR,
                            "第 " + (i + 1) + " 项(" + code + ") 不能在 composite 与 system/business 之间转换");
                }
                Integer status = resolveItemStatus(item.getStatus(), item.getDisabled());
                if (status != null) {
                    entity.setStatus(status);
                }
            }

            entity.setType(type);
            entity.setName(item.getName());
            if (item.getGroupName() != null) entity.setGroupName(item.getGroupName());
            if (item.getIcon() != null) entity.setIcon(item.getIcon());
            if (item.getDescription() != null) entity.setDescription(item.getDescription());
            if (item.getSort() != null) entity.setSort(item.getSort());
            if (item.getVersion() != null) entity.setVersion(item.getVersion());
            if (item.getChildTypes() != null) {
                List<String> childTypes = normalizeChildTypes(item.getChildTypes());
                validateChildTypes(childTypes, batchKnownCodes);
                entity.setChildTypes(childTypes);
            }

            validatePayload(type, item.getSchema(), item.getContent(), creating);
            if (creating) {
                mapper.insert(entity);
            } else {
                mapper.updateById(entity);
            }

            // Mongo 文档依赖 MySQL 雪花 ID，插入后再写
            if (item.getSchema() != null) {
                Map<String, Object> schema = creating
                        ? item.getSchema()
                        : preserveLoadingPlaceholder(entity.getId(), item.getSchema());
                ComponentSchemaDoc doc = saveSchema(entity.getId(), schema);
                entity.setSchemaRef(doc.getId());
                mapper.updateById(entity);
            }
            if (item.getContent() != null) {
                ComponentContentDoc doc = saveContent(entity.getId(), item.getContent());
                entity.setContentRef(doc.getId());
                mapper.updateById(entity);
            }

            if (creating) created++; else updated++;
            results.add(ComponentImportResultVO.Item.builder()
                    .id(String.valueOf(entity.getId()))
                    .code(code)
                    .action(creating ? "created" : "updated")
                    .build());
        }

        return ComponentImportResultVO.builder()
                .total(items.size())
                .created(created)
                .updated(updated)
                .items(results)
                .build();
    }

    @Override
    public PgComponent getById(Long id) {
        PgComponent entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "组件不存在");
        if (entity.getSchemaRef() != null) {
            schemaRepository.findById(entity.getSchemaRef())
                    .ifPresent(doc -> entity.setSchema(doc.getSchema()));
        }
        fillContent(entity);
        if (entity.getAuthorId() != null) {
            String currentAuthor = userNameClient.resolveNames(Set.of(entity.getAuthorId()))
                    .get(entity.getAuthorId());
            if (currentAuthor != null) {
                entity.setAuthor(currentAuthor);
            }
        }
        return entity;
    }

    @Override
    @Transactional
    public PgComponent update(Long id, ComponentCreateDTO dto) {
        PgComponent entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "组件不存在");
        // code 是 PageSchema 的 element.type，已被页面引用，不允许改；要替换请新建组件并停用旧行
        if (dto.getCode() != null && !dto.getCode().equals(entity.getCode())) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "组件编码不允许修改: " + entity.getCode());
        }

        String newType = dto.getType() != null ? normalizeType(dto.getType()) : entity.getType();
        // composite 与 system/business 的内容形态不同，不做隐式迁移
        if (isStructured(entity.getType()) != isStructured(newType)) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "组件类别不允许在 composite 与 system/business 之间转换");
        }
        validatePayload(newType, dto.getSchema(), dto.getContent(), false);
        List<String> childTypes = null;
        if (dto.getChildTypes() != null) {
            childTypes = normalizeChildTypes(dto.getChildTypes());
            validateChildTypes(childTypes, Set.of(entity.getCode()));
        }
        copyFromDTO(entity, dto);
        if (dto.getChildTypes() != null) {
            entity.setChildTypes(childTypes);
        }

        if (dto.getSchema() != null) {
            ComponentSchemaDoc doc = saveSchema(id, dto.getSchema());
            entity.setSchemaRef(doc.getId());
            entity.setSchema(doc.getSchema());
        }
        if (dto.getContent() != null) {
            ComponentContentDoc doc = saveContent(id, dto.getContent());
            entity.setContentRef(doc.getId());
            entity.setContent(doc.getContent());
        }

        mapper.updateById(entity);
        return entity;
    }

    @Override
    @Transactional
    public void delete(Long id) {
        PgComponent entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "组件不存在");
        mapper.deleteById(id);
        // 两类内容都按 componentId 清理，兼容历史数据与 ref 不一致的情况
        schemaRepository.deleteByComponentId(String.valueOf(id));
        contentRepository.deleteByComponentId(String.valueOf(id));
    }

    private void fillSchema(List<PgComponent> components) {
        if (components == null || components.isEmpty()) {
            return;
        }
        Set<String> refs = components.stream()
                .map(PgComponent::getSchemaRef)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (refs.isEmpty()) {
            return;
        }
        Map<String, Map<String, Object>> schemaById = new HashMap<>();
        schemaRepository.findAllById(refs).forEach(doc -> {
            if (doc.getId() != null && doc.getSchema() != null) {
                schemaById.put(doc.getId(), doc.getSchema());
            }
        });
        components.forEach(component -> component.setSchema(schemaById.get(component.getSchemaRef())));
    }

    private void fillContent(List<PgComponent> components) {
        if (components == null || components.isEmpty()) {
            return;
        }
        Set<String> refs = components.stream()
                .map(PgComponent::getContentRef)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (refs.isEmpty()) {
            return;
        }
        Map<String, Map<String, Object>> contentById = new HashMap<>();
        contentRepository.findAllById(refs).forEach(doc -> {
            if (doc.getId() != null && doc.getContent() != null) {
                contentById.put(doc.getId(), doc.getContent());
            }
        });
        components.forEach(component -> component.setContent(contentById.get(component.getContentRef())));
    }

    private void fillContent(PgComponent component) {
        if (component == null || component.getContentRef() == null) {
            return;
        }
        contentRepository.findById(component.getContentRef())
                .ifPresent(doc -> component.setContent(doc.getContent()));
    }

    /**
     * 前端使用 draft/published/offline/deprecated；数据库仍是 TINYINT。
     * 同时兼容直接传 0/1/2/3，避免前端在过渡期混用。
     */
    private Integer resolveStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String value = status.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "draft" -> 0;
            case "published" -> 1;
            case "offline" -> 2;
            case "deprecated" -> 3;
            case "0" -> 0;
            case "1" -> 1;
            case "2" -> 2;
            case "3" -> 3;
            default -> throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的组件状态: " + status);
        };
    }

    private void copyFromDTO(PgComponent entity, ComponentCreateDTO dto) {
        if (dto.getCode() != null) entity.setCode(dto.getCode());
        if (dto.getName() != null) entity.setName(dto.getName());
        if (dto.getType() != null) entity.setType(normalizeType(dto.getType()));
        if (dto.getGroupName() != null) entity.setGroupName(dto.getGroupName());
        if (dto.getIcon() != null) entity.setIcon(dto.getIcon());
        if (dto.getDescription() != null) entity.setDescription(dto.getDescription());
        if (dto.getStatus() != null) entity.setStatus(dto.getStatus());
        if (dto.getSort() != null) entity.setSort(dto.getSort());
        if (dto.getVersion() != null) entity.setVersion(dto.getVersion());
        if (dto.getChildTypes() != null) entity.setChildTypes(dto.getChildTypes());
        // author / authorId 是创建者信息，更新时不变
    }

    /**
     * system / business 用 schema（描述符），composite 用 content（组合结构），二者互斥。
     */
    private void validatePayload(String type, Map<String, Object> schema, Map<String, Object> content,
                                 boolean creating) {
        if (isStructured(type)) {
            if (content != null) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "system/business 组件不支持 content，请使用 schema");
            }
            if (creating && schema == null) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "system/business 组件必须提供 schema");
            }
        } else if (schema != null) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "composite 组件不支持 schema，请使用 content");
        }
    }

    /**
     * 规范化 childTypes：去首尾空格、忽略空串、保序去重；null 保持 null（不限制），空数组保持空（不限制）。
     * {@code __none__} 表示「禁止任何子组件」，不能与具体类型共存。
     */
    private List<String> normalizeChildTypes(List<String> childTypes) {
        if (childTypes == null) {
            return null;
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String raw : childTypes) {
            if (raw == null) {
                continue;
            }
            String value = raw.trim();
            if (!value.isEmpty()) {
                normalized.add(value);
            }
        }
        if (normalized.isEmpty()) {
            return new ArrayList<>();
        }
        if (normalized.contains(CHILD_NONE) && normalized.size() > 1) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "childTypes 中 " + CHILD_NONE + " 不能与其它组件类型共存");
        }
        return new ArrayList<>(normalized);
    }

    /**
     * 最小校验：只要求引用的类型存在（未删除组件 code，或结构节点 Tab），不要求处于启用状态；
     * 不做插槽维度校验，也不做环检测（历史数据里 Text→Text、宽名单自引用是合法的）。
     */
    private void validateChildTypes(List<String> childTypes, Set<String> extraKnownCodes) {
        if (childTypes == null || childTypes.isEmpty()) {
            return;
        }
        if (childTypes.size() == 1 && CHILD_NONE.equals(childTypes.get(0))) {
            return;
        }
        if (childTypes.contains(CHILD_NONE)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "childTypes 中 " + CHILD_NONE + " 不能与其它组件类型共存");
        }
        Set<String> known = loadKnownComponentCodes();
        if (extraKnownCodes != null) {
            known.addAll(extraKnownCodes);
        }
        known.add(STRUCTURAL_TAB);
        List<String> missing = childTypes.stream()
                .filter(type -> !known.contains(type))
                .toList();
        if (!missing.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "childTypes 包含不存在的组件类型: " + String.join(", ", missing));
        }
    }

    private Set<String> loadKnownComponentCodes() {
        List<PgComponent> components = mapper.selectList(
                new LambdaQueryWrapper<PgComponent>().select(PgComponent::getCode));
        Set<String> codes = new LinkedHashSet<>();
        if (components != null) {
            for (PgComponent component : components) {
                if (component.getCode() != null) {
                    codes.add(component.getCode());
                }
            }
        }
        return codes;
    }

    private String codeOf(String code) {
        return code == null ? "" : code.trim();
    }

    /**
     * import 覆盖已存在组件的 schema 时，如果入参没有显式给 loadingPlaceholder，
     * 保留旧描述符里的该字段（避免系统组件同步把管理端改过的默认值冲掉）。
     * 只作用于 import；管理端"恢复内置默认"走 /components/update，会显式删除字段，不受影响。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> preserveLoadingPlaceholder(Long componentId, Map<String, Object> incomingSchema) {
        if (incomingSchema == null) {
            return null;
        }
        Object configObj = incomingSchema.get("config");
        Map<String, Object> incomingConfig;
        if (configObj instanceof Map<?, ?> map) {
            incomingConfig = new LinkedHashMap<>();
            map.forEach((key, value) -> incomingConfig.put(String.valueOf(key), value));
            if (incomingConfig.containsKey("loadingPlaceholder")) {
                return incomingSchema;
            }
        } else if (configObj == null) {
            incomingConfig = new LinkedHashMap<>();
        } else {
            return incomingSchema;
        }

        ComponentSchemaDoc existing = schemaRepository.findByComponentId(String.valueOf(componentId));
        if (existing == null || existing.getSchema() == null) {
            return incomingSchema;
        }
        Object oldConfig = existing.getSchema().get("config");
        if (!(oldConfig instanceof Map<?, ?> oldMap) || !oldMap.containsKey("loadingPlaceholder")) {
            return incomingSchema;
        }
        incomingConfig.put("loadingPlaceholder", deepCopy(oldMap.get("loadingPlaceholder")));
        Map<String, Object> merged = new LinkedHashMap<>(incomingSchema);
        merged.put("config", incomingConfig);
        return merged;
    }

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

    /** status 优先；兼容旧注册表导出的 disabled=0/1 */
    private Integer resolveItemStatus(Integer status, Integer disabled) {
        if (status != null) {
            return status;
        }
        return disabled == null ? null : (Integer.valueOf(1).equals(disabled) ? 0 : 1);
    }

    private boolean isStructured(String type) {
        return SCHEMA_TYPES.contains(type);
    }

    private ComponentSchemaDoc saveSchema(Long componentId, Map<String, Object> schema) {
        String componentKey = String.valueOf(componentId);
        ComponentSchemaDoc doc = schemaRepository.findByComponentId(componentKey);
        LocalDateTime now = LocalDateTime.now();
        if (doc == null) {
            doc = new ComponentSchemaDoc();
            doc.setComponentId(componentKey);
            doc.setCreatedAt(now);
        }
        doc.setSchema(schema);
        doc.setUpdatedAt(now);
        return schemaRepository.save(doc);
    }

    private ComponentContentDoc saveContent(Long componentId, Map<String, Object> content) {
        String componentKey = String.valueOf(componentId);
        ComponentContentDoc doc = contentRepository.findByComponentId(componentKey);
        if (doc == null) {
            doc = new ComponentContentDoc();
            doc.setComponentId(componentKey);
        }
        doc.setContent(content);
        return contentRepository.save(doc);
    }

    /**
     * 组件类别只允许 system / composite / business；缺省按 composite（自定义组件）处理。
     */
    private String normalizeType(String type) {
        String value = type.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "system", "composite", "business" -> value;
            default -> throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的组件类别: " + type);
        };
    }

    private Map<Long, String> loadAuthorNames(List<PgComponent> components) {
        Set<Long> authorIds = components.stream()
                .map(PgComponent::getAuthorId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return userNameClient.resolveNames(authorIds);
    }
}
