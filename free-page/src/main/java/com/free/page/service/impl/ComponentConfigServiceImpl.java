package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.page.mapper.PgComponentMapper;
import com.free.page.model.document.ComponentSchemaDoc;
import com.free.page.model.entity.PgComponent;
import com.free.page.model.vo.ComponentConfigVO;
import com.free.page.repository.ComponentSchemaRepository;
import com.free.page.service.ComponentConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 编辑器组件面板视图。
 * <p>
 * 组件已统一存 {@code pg_component}；这里只做「面板契约 → 统一组件表 + Mongo 描述符」的字段投影：
 * type↔code、source↔类别、disabled↔status、defaultConfig↔schema.config。
 * 旧的 {@code /api/component-configs/*} 接口已移除，本服务只被 bootstrap 使用。
 */
@Service
@RequiredArgsConstructor
public class ComponentConfigServiceImpl implements ComponentConfigService {

    private final PgComponentMapper mapper;
    private final ComponentSchemaRepository schemaRepository;

    @Override
    public List<ComponentConfigVO> list() {
        List<PgComponent> components = mapper.selectList(
                new LambdaQueryWrapper<PgComponent>()
                        .orderByAsc(PgComponent::getSort)
                        .orderByAsc(PgComponent::getId)
        );
        Map<String, ComponentSchemaDoc> schemas = loadSchemas(components);
        return components.stream()
                .map(component -> toVO(component, schemas.get(component.getSchemaRef())))
                .toList();
    }

    /**
     * 批量取描述符，避免逐行按 ref 查询 Mongo（N+1）。
     */
    private Map<String, ComponentSchemaDoc> loadSchemas(List<PgComponent> components) {
        Set<String> refs = components.stream()
                .map(PgComponent::getSchemaRef)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (refs.isEmpty()) {
            return Map.of();
        }
        return schemaRepository.findAllById(refs).stream()
                .collect(Collectors.toMap(ComponentSchemaDoc::getId, doc -> doc));
    }

    private ComponentConfigVO toVO(PgComponent component, ComponentSchemaDoc schemaDoc) {
        boolean system = "system".equals(component.getType());
        Map<String, Object> schema = schemaDoc != null ? schemaDoc.getSchema() : null;
        return ComponentConfigVO.builder()
                .id(String.valueOf(component.getId()))
                .type(component.getCode())
                .category(component.getType())
                .source(system ? "system" : "custom")
                .name(component.getName())
                .groupName(component.getGroupName())
                .icon(component.getIcon())
                .sort(component.getSort())
                .disabled(Integer.valueOf(1).equals(component.getStatus()) ? 0 : 1)
                .childTypes(component.getChildTypes())
                .defaultConfig(schema != null ? schema.get("config") : null)
                .build();
    }
}
