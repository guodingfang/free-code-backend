package com.free.system.convert;

import com.free.system.model.entity.SysUser;
import com.free.system.model.vo.LoginVO;
import com.free.system.model.vo.MeVO;
import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;

import java.util.List;

/**
 * 认证响应里的用户信息投影。
 * <p>
 * login / exchange / me 三处字段完全一致，统一收口到这里。
 */
@Mapper(componentModel = "spring",
        unmappedTargetPolicy = ReportingPolicy.ERROR,
        unmappedSourcePolicy = ReportingPolicy.IGNORE)
public interface AuthConverter {

    LoginVO.UserInfo toLoginUserInfo(SysUser user, List<Long> roleIds);

    MeVO.UserInfo toMeUserInfo(SysUser user, List<Long> roleIds);
}
