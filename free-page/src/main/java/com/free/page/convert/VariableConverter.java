package com.free.page.convert;

import com.free.page.model.entity.PgVariable;
import com.free.page.model.vo.PublicVariableVO;
import com.free.page.model.vo.VariableVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

import java.util.List;

/** 变量实体到 VO 的投影；模块归属由 service 传入。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface VariableConverter {

    @Mapping(target = "moduleIds", source = "moduleIds",
            defaultExpression = "java(java.util.List.of())")
    VariableVO toVO(PgVariable entity, List<Long> moduleIds);

    PublicVariableVO toPublicVO(PgVariable entity);
}
