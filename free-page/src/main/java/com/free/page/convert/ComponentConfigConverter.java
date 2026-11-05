package com.free.page.convert;

import com.free.page.model.entity.PgComponent;
import com.free.page.model.vo.ComponentConfigVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Mappings;
import org.mapstruct.ReportingPolicy;

/**
 * 组件注册元数据到编辑器配置 VO 的投影。
 * <p>
 * 对外字段与存储字段不同名：{@code type←code}、{@code category←type}，
 * {@code source} / {@code disabled} 由来源与上下架状态派生；默认配置在 Mongo，由 service 补。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface ComponentConfigConverter {

    @Mappings({
            @Mapping(target = "type", source = "code"),
            @Mapping(target = "category", source = "type"),
            @Mapping(target = "source",
                    expression = "java(\"system\".equals(component.getType()) ? \"system\" : \"custom\")"),
            @Mapping(target = "disabled",
                    expression = "java(Integer.valueOf(1).equals(component.getStatus()) ? 0 : 1)"),
            @Mapping(target = "defaultConfig", ignore = true)
    })
    ComponentConfigVO toVO(PgComponent component);
}
