package com.free.page.convert;

import com.free.page.model.entity.PgMaterialSpace;
import com.free.page.model.vo.MaterialSpaceVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** 物料空间实体到 VO 的投影；物料数量由 service 统计后传入。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface MaterialSpaceConverter {

    @Mapping(target = "defaultSpace",
            expression = "java(entity.getIsDefault() != null && entity.getIsDefault() == 1)")
    MaterialSpaceVO toVO(PgMaterialSpace entity, long materialCount);
}
