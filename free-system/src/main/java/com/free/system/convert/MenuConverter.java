package com.free.system.convert;

import com.free.system.model.entity.SysMenu;
import com.free.system.model.vo.MenuVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** 菜单实体到 VO 的投影；父子关系由 service 构树。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface MenuConverter {

    @Mapping(target = "children", ignore = true)
    MenuVO toVO(SysMenu menu);
}
