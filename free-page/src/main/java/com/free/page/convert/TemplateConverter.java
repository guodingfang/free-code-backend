package com.free.page.convert;

import com.free.page.model.entity.PgTemplate;
import com.free.page.model.vo.TemplateVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** 模板实体到 VO 的投影；Schema 在 Mongo，由 service 按 schemaRef 补。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface TemplateConverter {

    @Mapping(target = "schema", ignore = true)
    TemplateVO toVO(PgTemplate template);
}
