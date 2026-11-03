package com.free.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.system.aspect.AuditLog;
import com.free.system.mapper.SysMenuMapper;
import com.free.system.mapper.SysRoleMapper;
import com.free.system.mapper.SysRoleMenuMapper;
import com.free.system.mapper.SysUserRoleMapper;
import com.free.system.model.dto.RoleCreateDTO;
import com.free.system.model.entity.SysMenu;
import com.free.system.model.entity.SysRole;
import com.free.system.model.entity.SysRoleMenu;
import com.free.system.model.entity.SysUserRole;
import com.free.system.model.vo.RoleVO;
import com.free.system.service.RoleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RoleServiceImpl implements RoleService {

    private final SysRoleMapper roleMapper;
    private final SysRoleMenuMapper roleMenuMapper;
    private final SysMenuMapper menuMapper;
    private final SysUserRoleMapper userRoleMapper;

    @Override
    public List<RoleVO> list(String keyword) {
        LambdaQueryWrapper<SysRole> wrapper = new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getDeleted, 0)
                .like(keyword != null && !keyword.isEmpty(), SysRole::getName, keyword)
                .or()
                .like(keyword != null && !keyword.isEmpty(), SysRole::getCode, keyword)
                .orderByAsc(SysRole::getId);
        List<SysRole> roles = roleMapper.selectList(wrapper);
        return roles.stream().map(this::toVO).collect(Collectors.toList());
    }

    @Override
    @Transactional
    @AuditLog(action = "CREATE_ROLE", actionLabel = "创建角色", targetType = "role",
            targetId = "#result.id", detail = "#dto.name")
    public RoleVO create(RoleCreateDTO dto) {
        // 检查编码是否已存在
        Long count = roleMapper.selectCount(
                new LambdaQueryWrapper<SysRole>()
                        .eq(SysRole::getCode, dto.getCode())
                        .eq(SysRole::getDeleted, 0)
        );
        if (count > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "角色编码已存在");
        }

        SysRole role = new SysRole();
        role.setCode(dto.getCode());
        role.setName(dto.getName());
        role.setDescription(dto.getDescription());
        role.setIsBuiltin(0);
        roleMapper.insert(role);

        // 保存角色-菜单关联
        saveRoleMenus(role.getId(), dto.getMenuCodes());

        return toVO(role);
    }

    @Override
    public RoleVO getById(Long id) {
        SysRole role = roleMapper.selectById(id);
        if (role == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "角色不存在");
        }
        return toVO(role);
    }

    @Override
    @Transactional
    @AuditLog(action = "UPDATE_ROLE", actionLabel = "更新角色", targetType = "role",
            targetId = "#id", detail = "#dto.name")
    public RoleVO update(Long id, RoleCreateDTO dto) {
        SysRole role = roleMapper.selectById(id);
        if (role == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "角色不存在");
        }

        if (dto.getCode() != null) role.setCode(dto.getCode());
        if (dto.getName() != null) role.setName(dto.getName());
        if (dto.getDescription() != null) role.setDescription(dto.getDescription());
        roleMapper.updateById(role);

        // 更新角色-菜单关联
        if (dto.getMenuCodes() != null) {
            roleMenuMapper.delete(
                    new LambdaQueryWrapper<SysRoleMenu>().eq(SysRoleMenu::getRoleId, id)
            );
            saveRoleMenus(id, dto.getMenuCodes());
        }

        return toVO(role);
    }

    @Override
    @Transactional
    @AuditLog(action = "DELETE_ROLE", actionLabel = "删除角色", targetType = "role", targetId = "#id")
    public void delete(Long id) {
        SysRole role = roleMapper.selectById(id);
        if (role == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "角色不存在");
        }
        if (role.getIsBuiltin() != null && role.getIsBuiltin() == 1) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "内置角色不可删除");
        }

        // 检查是否有用户引用此角色
        Long userCount = userRoleMapper.selectCount(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getRoleId, id)
        );
        if (userCount > 0) {
            throw new BusinessException(ResultCode.REFERENCE_CONFLICT, "该角色下存在用户，无法删除");
        }

        // 删除角色-菜单关联
        roleMenuMapper.delete(
                new LambdaQueryWrapper<SysRoleMenu>().eq(SysRoleMenu::getRoleId, id)
        );
        // 逻辑删除角色
        roleMapper.deleteById(id);
    }

    private void saveRoleMenus(Long roleId, List<String> menuCodes) {
        if (menuCodes == null || menuCodes.isEmpty()) return;
        for (String code : menuCodes) {
            SysMenu menu = menuMapper.selectOne(
                    new LambdaQueryWrapper<SysMenu>().eq(SysMenu::getCode, code)
            );
            if (menu != null) {
                SysRoleMenu rm = new SysRoleMenu();
                rm.setRoleId(roleId);
                rm.setMenuId(menu.getId());
                roleMenuMapper.insert(rm);
            }
        }
    }

    private RoleVO toVO(SysRole role) {
        // 查询角色关联的菜单权限码
        List<Long> menuIds = roleMenuMapper.selectList(
                new LambdaQueryWrapper<SysRoleMenu>().eq(SysRoleMenu::getRoleId, role.getId())
        ).stream().map(SysRoleMenu::getMenuId).collect(Collectors.toList());

        List<String> menuCodes;
        if ("admin".equals(role.getCode())) {
            menuCodes = List.of("*");
        } else if (!menuIds.isEmpty()) {
            menuCodes = menuMapper.selectBatchIds(menuIds).stream()
                    .map(SysMenu::getCode).collect(Collectors.toList());
        } else {
            menuCodes = List.of();
        }

        return RoleVO.builder()
                .id(String.valueOf(role.getId()))
                .code(role.getCode())
                .name(role.getName())
                .description(role.getDescription())
                .isBuiltin(role.getIsBuiltin())
                .menuCodes(menuCodes)
                .createdAt(role.getCreatedAt())
                .updatedAt(role.getUpdatedAt())
                .build();
    }
}
