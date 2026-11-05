package com.free.page.convert;

import com.free.page.model.entity.PgDict;
import com.free.page.model.vo.DictVO;
import com.free.page.model.vo.PublicDictVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

import java.util.List;

/** 字典实体到 VO 的投影；模块归属由 service 传入。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface DictConverter {

    @Mapping(target = "moduleIds", source = "moduleIds",
            defaultExpression = "java(java.util.List.of())")
    DictVO toVO(PgDict entity, List<Long> moduleIds);

    PublicDictVO toPublicVO(PgDict entity);
}
