package com.free.knowledge.convert;

import com.free.knowledge.model.entity.RqComponentCapability;
import com.free.knowledge.model.vo.ComponentCapabilityVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Mappings;
import org.mapstruct.ReportingPolicy;

/**
 * 组件能力实体到 VO 的投影。
 * <p>
 * 存储上是单个 contract，对外按 props / events / slots / binding / styleDefaults / examples
 * 六个具名字段返回；列表接口用 {@link #toSummaryVO} 不返回契约明细。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface ComponentCapabilityConverter {

    @Mappings({
            @Mapping(target = "propsSchema", source = "contract.props"),
            @Mapping(target = "eventsSchema", source = "contract.events"),
            @Mapping(target = "slotsSchema", source = "contract.slots"),
            @Mapping(target = "bindingSchema", source = "contract.binding"),
            @Mapping(target = "styleDefaults", source = "contract.styleDefaults"),
            @Mapping(target = "examples", source = "contract.examples"),
            @Mapping(target = "childTypes",
                    expression = "java(entity.getChildTypes() == null ? java.util.List.of() : entity.getChildTypes())")
    })
    ComponentCapabilityVO toVO(RqComponentCapability entity);

    @Mappings({
            @Mapping(target = "propsSchema", ignore = true),
            @Mapping(target = "eventsSchema", ignore = true),
            @Mapping(target = "slotsSchema", ignore = true),
            @Mapping(target = "bindingSchema", ignore = true),
            @Mapping(target = "styleDefaults", ignore = true),
            @Mapping(target = "examples", ignore = true),
            @Mapping(target = "childTypes",
                    expression = "java(entity.getChildTypes() == null ? java.util.List.of() : entity.getChildTypes())")
    })
    ComponentCapabilityVO toSummaryVO(RqComponentCapability entity);
}
