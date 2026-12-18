package com.free.page.convert;

import com.free.page.model.entity.PgModule;
import com.free.page.model.vo.ModuleVO;
import com.free.page.model.vo.PublicModuleVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Mappings;
import org.mapstruct.ReportingPolicy;

/** 模块实体到 VO 的投影；环境配置解析与脱敏由 service 回填。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface ModuleConverter {

    @Mapping(target = "materialSpaceIds", ignore = true)
    ModuleVO toVO(PgModule entity);

    @Mappings({
            @Mapping(target = "envs", ignore = true),
            @Mapping(target = "interceptors", ignore = true)
    })
    PublicModuleVO toPublicVO(ModuleVO module);
}
