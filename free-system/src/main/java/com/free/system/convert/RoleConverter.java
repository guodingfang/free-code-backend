package com.free.system.convert;

import com.free.system.model.entity.SysRole;
import com.free.system.model.vo.RoleVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** 角色实体到 VO 的投影；菜单权限码由 service 查询后回填。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface RoleConverter {

    @Mapping(target = "menuCodes", ignore = true)
    RoleVO toVO(SysRole role);
}
