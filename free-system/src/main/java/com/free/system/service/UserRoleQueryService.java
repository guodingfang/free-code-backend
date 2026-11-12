package com.free.system.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.system.mapper.SysRoleMapper;
import com.free.system.mapper.SysUserRoleMapper;
import com.free.system.model.entity.SysRole;
import com.free.system.model.entity.SysUserRole;
import com.free.system.model.vo.UserRolesVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class UserRoleQueryService {

    private final SysUserRoleMapper userRoleMapper;
    private final SysRoleMapper roleMapper;

    public UserRolesVO get(Long userId) {
        List<SysUserRole> relations = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, userId));
        List<Long> roleIds = relations.stream().map(SysUserRole::getRoleId).distinct().toList();
        List<String> codes = new ArrayList<>();
        if (!roleIds.isEmpty()) {
            List<SysRole> roles = roleMapper.selectBatchIds(roleIds);
            codes.addAll(roles.stream().map(SysRole::getCode).filter(code -> code != null).toList());
        }
        return UserRolesVO.builder()
                .userId(userId)
                .roleIds(roleIds)
                .roleCodes(codes)
                .build();
    }
}
