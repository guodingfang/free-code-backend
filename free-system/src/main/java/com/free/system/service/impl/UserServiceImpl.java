package com.free.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.system.aspect.AuditLog;
import com.free.system.mapper.SysUserMapper;
import com.free.system.mapper.SysUserRoleMapper;
import com.free.system.model.dto.ResetPwdDTO;
import com.free.system.model.dto.UserCreateDTO;
import com.free.system.model.dto.UserUpdateDTO;
import com.free.system.model.entity.SysUser;
import com.free.system.model.entity.SysUserRole;
import com.free.system.model.vo.UserNameVO;
import com.free.system.model.vo.UserVO;
import com.free.system.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final SysUserMapper userMapper;
    private final SysUserRoleMapper userRoleMapper;

    @Override
    public PageResult<UserVO> list(Integer page, Integer pageSize, String keyword, Integer status, Long roleId) {
        // 分页查询
        Page<SysUser> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);

        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getDeleted, 0)
                .like(StringUtils.hasText(keyword), SysUser::getUsername, keyword)
                .or()
                .like(StringUtils.hasText(keyword), SysUser::getNickname, keyword)
                .eq(status != null, SysUser::getStatus, status)
                .orderByDesc(SysUser::getUpdatedAt);

        // 如果按角色筛选，先查角色关联的用户 ID
        if (roleId != null) {
            List<Long> userIds = userRoleMapper.selectList(
                    new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getRoleId, roleId)
            ).stream().map(SysUserRole::getUserId).collect(Collectors.toList());

            if (userIds.isEmpty()) {
                return PageResult.of(List.of(), 0);
            }
            wrapper.in(SysUser::getId, userIds);
        }

        Page<SysUser> result = userMapper.selectPage(pageParam, wrapper);

        List<UserVO> voList = result.getRecords().stream().map(this::toVO).collect(Collectors.toList());
        return PageResult.of(voList, result.getTotal());
    }

    @Override
    @Transactional
    @AuditLog(action = "CREATE_USER", actionLabel = "创建用户", targetType = "user",
            targetId = "#result.id", detail = "#dto.username")
    public UserVO create(UserCreateDTO dto) {
        // 检查用户名是否已存在
        Long count = userMapper.selectCount(
                new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getUsername, dto.getUsername())
                        .eq(SysUser::getDeleted, 0)
        );
        if (count > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "用户名已存在");
        }

        SysUser user = new SysUser();
        user.setUsername(dto.getUsername());
        user.setNickname(dto.getNickname());
        user.setPassword(org.springframework.security.crypto.bcrypt.BCrypt.hashpw(dto.getPassword(),
                org.springframework.security.crypto.bcrypt.BCrypt.gensalt()));
        user.setStatus(dto.getStatus() != null ? dto.getStatus() : 1);
        userMapper.insert(user);

        // 保存角色关联
        if (dto.getRoleIds() != null && !dto.getRoleIds().isEmpty()) {
            for (Long roleId : dto.getRoleIds()) {
                SysUserRole ur = new SysUserRole();
                ur.setUserId(user.getId());
                ur.setRoleId(roleId);
                userRoleMapper.insert(ur);
            }
        }

        return toVO(user);
    }

    @Override
    public UserVO getById(Long id) {
        SysUser user = userMapper.selectById(id);
        if (user == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
        }
        return toVO(user);
    }

    @Override
    @Transactional
    @AuditLog(action = "UPDATE_USER", actionLabel = "更新用户", targetType = "user",
            targetId = "#id", detail = "#dto.username")
    public UserVO update(Long id, UserCreateDTO dto) {
        SysUser user = userMapper.selectById(id);
        if (user == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
        }

        if (dto.getNickname() != null) user.setNickname(dto.getNickname());
        if (dto.getStatus() != null) user.setStatus(dto.getStatus());
        if (dto.getPassword() != null && !dto.getPassword().isEmpty()) {
            user.setPassword(org.springframework.security.crypto.bcrypt.BCrypt.hashpw(dto.getPassword(),
                    org.springframework.security.crypto.bcrypt.BCrypt.gensalt()));
        }
        userMapper.updateById(user);

        // 更新角色关联
        if (dto.getRoleIds() != null) {
            userRoleMapper.delete(
                    new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, id)
            );
            for (Long roleId : dto.getRoleIds()) {
                SysUserRole ur = new SysUserRole();
                ur.setUserId(id);
                ur.setRoleId(roleId);
                userRoleMapper.insert(ur);
            }
        }

        return toVO(user);
    }

    @Override
    @AuditLog(action = "DELETE_USER", actionLabel = "删除用户", targetType = "user", targetId = "#id")
    public void delete(Long id) {
        SysUser user = userMapper.selectById(id);
        if (user == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
        }
        userMapper.deleteById(id); // 逻辑删除
    }

    @Override
    @AuditLog(action = "RESET_PASSWORD", actionLabel = "重置密码", targetType = "user", targetId = "#id")
    public void resetPassword(Long id, ResetPwdDTO dto) {
        SysUser user = userMapper.selectById(id);
        if (user == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
        }
        user.setPassword(org.springframework.security.crypto.bcrypt.BCrypt.hashpw(dto.getNewPassword(),
                org.springframework.security.crypto.bcrypt.BCrypt.gensalt()));
        userMapper.updateById(user);
    }

    @Override
    public List<UserNameVO> namesByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        // 去重并限制上限；@TableLogic 会自动过滤已删除用户，调用方回退到名称快照
        List<Long> distinctIds = ids.stream()
                .filter(Objects::nonNull)
                .distinct()
                .limit(200)
                .collect(Collectors.toList());
        if (distinctIds.isEmpty()) {
            return List.of();
        }
        return userMapper.selectBatchIds(distinctIds).stream()
                .map(user -> UserNameVO.builder()
                        .id(String.valueOf(user.getId()))
                        .username(user.getUsername())
                        .nickname(user.getNickname())
                        .build())
                .collect(Collectors.toList());
    }

    private UserVO toVO(SysUser user) {
        List<String> roleIds = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, user.getId())
        ).stream().map(ur -> String.valueOf(ur.getRoleId())).collect(Collectors.toList());

        return UserVO.builder()
                .id(String.valueOf(user.getId()))
                .username(user.getUsername())
                .nickname(user.getNickname())
                .status(user.getStatus())
                .roleIds(roleIds)
                .createdAt(user.getCreatedAt())
                .updatedAt(user.getUpdatedAt())
                .build();
    }
}
