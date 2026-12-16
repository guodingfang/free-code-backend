package com.free.page.convert;

import com.free.page.model.entity.PgMaterial;
import com.free.page.model.vo.MaterialVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** 物料实体到 VO 的投影；对外 URL 由 service 根据 assetKey 生成后传入。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface MaterialConverter {

    @Mapping(target = "url", source = "url")
    MaterialVO toVO(PgMaterial entity, String url);
}
