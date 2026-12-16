package com.free.page.convert;

import com.free.page.model.entity.PgMaterial;
import com.free.page.model.vo.MaterialVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** 物料实体到 VO 的投影；对外 URL 与空间名由 service 补齐后传入。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface MaterialConverter {

    @Mapping(target = "url", source = "url")
    @Mapping(target = "spaceName", source = "spaceName")
    @Mapping(target = "tags",
            expression = "java(entity.getTags() == null ? java.util.List.of() : entity.getTags())")
    MaterialVO toVO(PgMaterial entity, String url, String spaceName);
}
