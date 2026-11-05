package com.free.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.system.aspect.AuditLog;
import com.free.system.convert.UserConverter;
import com.free.system.mapper.SysUserMapper;
import com.free.system.mapper.SysUserRoleMapper;
import com.free.system.model.dto.ResetPwdDTO;
import com.free.system.model.dto.UserCreateDTO;
import com.free.system.model.dto.UserUpdateDTO;
import com.free.system.model.entity.SysUser;
import com.free.system.model.entity.SysUserRole;
import com.free.system.model.vo.UserNameVO;
import com.free.system.model.vo.UserVO;
import com.free.system.service.SessionService;
import com.free.system.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private static final String PERM_CACHE_PREFIX = "sys:perm:";

    private final SysUserMapper userMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final UserConverter userConverter;
    private final SessionService sessionService;
    private final StringRedisTemplate redisTemplate;

    @Override
    public PageResult<UserVO> list(Integer page, Integer pageSize, String keyword, Integer status, Long roleId) {
        // 分页查询
        Page<SysUser> pageParam = new Page<>(page != null ? page : 1, pageSize != null ? pageSize : 10);

        // keyword 的两个 LIKE 必须包在一对括号里，否则 OR 会与 status / deleted 同级，
        // 变成 (deleted=0 AND username LIKE ?) OR (nickname LIKE ? AND status=?) —— 已删用户和状态过滤都会失效。
        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getDeleted, 0)
                .eq(status != null, SysUser::getStatus, status)
                .and(StringUtils.hasText(keyword), w -> w
                        .like(SysUser::getUsername, keyword)
                        .or()
                        .like(SysUser::getNickname, keyword))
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

        boolean passwordChanged = false;
        boolean roleChanged = false;

        if (dto.getNickname() != null) user.setNickname(dto.getNickname());
        // 状态变更（含停用）后旧会话必须失效，否则被停用账号仍能用到 refresh token 过期
        boolean statusChanged = dto.getStatus() != null && !dto.getStatus().equals(user.getStatus());
        if (dto.getStatus() != null) user.setStatus(dto.getStatus());
        if (dto.getPassword() != null && !dto.getPassword().isEmpty()) {
            user.setPassword(org.springframework.security.crypto.bcrypt.BCrypt.hashpw(dto.getPassword(),
                    org.springframework.security.crypto.bcrypt.BCrypt.gensalt()));
            passwordChanged = true;
        }
        userMapper.updateById(user);

        // 更新角色关联
        if (dto.getRoleIds() != null) {
            Set<Long> oldRoleIds = new HashSet<>(userRoleMapper.selectList(
                    new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, id)
            ).stream().map(SysUserRole::getRoleId).collect(Collectors.toList()));
            roleChanged = !oldRoleIds.equals(new HashSet<>(dto.getRoleIds()));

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

        if (passwordChanged || statusChanged || roleChanged) {
            // 登录态与权限快照都可能已过期，统一作废
            sessionService.revokeAll(id);
            redisTemplate.delete(PERM_CACHE_PREFIX + id);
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
        // 删除后不能再凭旧 refresh token 续期（refresh 里会再次校验用户是否存在，这里显式兜底）
        sessionService.revokeAll(id);
        redisTemplate.delete(PERM_CACHE_PREFIX + id);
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
        // 改密后旧会话（尤其是 refresh token）立即失效
        sessionService.revokeAll(id);
        redisTemplate.delete(PERM_CACHE_PREFIX + id);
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
                .map(userConverter::toNameVO)
                .collect(Collectors.toList());
    }

    private UserVO toVO(SysUser user) {
        List<String> roleIds = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, user.getId())
        ).stream().map(ur -> String.valueOf(ur.getRoleId())).collect(Collectors.toList());

        UserVO vo = userConverter.toVO(user);
        vo.setRoleIds(roleIds);
        return vo;
    }
}
