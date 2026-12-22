package com.free.page.convert;

import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgPageEnv;
import com.free.page.model.entity.PgPageVersion;
import com.free.page.model.vo.PageEnvVO;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.PageVersionVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/**
 * 页面元数据 / 环境指针 / 版本快照到 VO 的投影。
 * <p>
 * 模块名、作者现名、环境列表等派生字段由 service 批量查询后回填。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface PageConverter {

    @Mapping(target = "moduleName", ignore = true)
    @Mapping(target = "envs", ignore = true)
    @Mapping(target = "deployedEnvs", ignore = true)
    PageMetaVO toMetaVO(PgPage page);

    PageEnvVO toEnvVO(PgPageEnv pointer);

    @Mapping(target = "envs", ignore = true)
    PageVersionVO toVersionVO(PgPageVersion version);
}
