package com.free.page.convert;

import com.free.page.model.entity.PgDataSource;
import com.free.page.model.vo.DataSourceVO;
import com.free.page.model.vo.PublicDataSourceVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Mappings;
import org.mapstruct.ReportingPolicy;

import java.util.List;

/**
 * 数据源实体到 VO 的投影。
 * <p>
 * 模块归属由 service 批量查询后传入；公开页面需要脱敏的 headers / 拦截器由 service 回填。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface DataSourceConverter {

    @Mapping(target = "moduleIds", source = "moduleIds",
            defaultExpression = "java(java.util.List.of())")
    DataSourceVO toVO(PgDataSource entity, List<Long> moduleIds);

    @Mappings({
            @Mapping(target = "headers", ignore = true),
            @Mapping(target = "interceptors", ignore = true)
    })
    PublicDataSourceVO toPublicVO(PgDataSource entity);
}
