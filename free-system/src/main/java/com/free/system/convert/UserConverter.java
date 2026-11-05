package com.free.system.convert;

import com.free.system.model.entity.SysUser;
import com.free.system.model.vo.UserNameVO;
import com.free.system.model.vo.UserVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** 用户实体到 VO 的投影；角色列表由 service 查询后回填。 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface UserConverter {

    @Mapping(target = "roleIds", ignore = true)
    UserVO toVO(SysUser user);

    UserNameVO toNameVO(SysUser user);
}
