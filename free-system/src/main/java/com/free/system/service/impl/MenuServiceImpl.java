package com.free.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.system.aspect.AuditLog;
import com.free.system.mapper.SysMenuMapper;
import com.free.system.mapper.SysRoleMenuMapper;
import com.free.system.model.dto.MenuCreateDTO;
import com.free.system.model.entity.SysMenu;
import com.free.system.model.entity.SysRoleMenu;
import com.free.system.model.enums.MenuType;
import com.free.system.model.vo.MenuVO;
import com.free.system.service.MenuService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class MenuServiceImpl implements MenuService {

    private final SysMenuMapper menuMapper;
    private final SysRoleMenuMapper roleMenuMapper;

    @Override
    public List<MenuVO> list(Long roleId) {
        if (roleId != null) {
            // 按角色筛选：查角色关联的菜单ID
            List<Long> menuIds = roleMenuMapper.selectList(
                    new LambdaQueryWrapper<SysRoleMenu>().eq(SysRoleMenu::getRoleId, roleId)
            ).stream().map(SysRoleMenu::getMenuId).collect(Collectors.toList());

            if (menuIds.isEmpty()) {
                return List.of();
            }
            List<SysMenu> menus = menuMapper.selectBatchIds(menuIds);
            List<MenuVO> voList = menus.stream().map(this::toVO).collect(Collectors.toList());
            return buildTree(voList, 0L);
        }
        return tree();
    }

    @Override
    public MenuVO getById(Long id) {
        SysMenu menu = menuMapper.selectById(id);
        if (menu == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "菜单不存在");
        }
        return toVO(menu);
    }

    @Override
    public List<MenuVO> tree() {
        List<SysMenu> allMenus = menuMapper.selectList(
                new LambdaQueryWrapper<SysMenu>().orderByAsc(SysMenu::getSort).orderByAsc(SysMenu::getId)
        );

        // 转为 VO
        List<MenuVO> voList = allMenus.stream().map(this::toVO).collect(Collectors.toList());

        // 构建树
        return buildTree(voList, 0L);
    }

    @Override
    @AuditLog(action = "CREATE_MENU", actionLabel = "创建菜单", targetType = "menu",
            targetId = "#result.id", detail = "#dto.label")
    public MenuVO create(MenuCreateDTO dto) {
        // 检查权限码是否已存在
        Long count = menuMapper.selectCount(
                new LambdaQueryWrapper<SysMenu>().eq(SysMenu::getCode, dto.getCode())
        );
        if (count > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "权限码已存在");
        }

        SysMenu menu = new SysMenu();
        menu.setParentId(dto.getParentId() != null ? dto.getParentId() : 0L);
        menu.setCode(dto.getCode());
        menu.setLabel(dto.getLabel());
        menu.setIcon(dto.getIcon());
        menu.setPath(dto.getPath());
        menu.setSort(dto.getSort() != null ? dto.getSort() : 0);
        menu.setVisible(dto.getVisible() != null ? dto.getVisible() : 1);
        menu.setType(MenuType.normalize(dto.getType(), MenuType.MENU.getCode()));
        menuMapper.insert(menu);

        return toVO(menu);
    }

    @Override
    @AuditLog(action = "UPDATE_MENU", actionLabel = "更新菜单", targetType = "menu",
            targetId = "#id", detail = "#dto.label")
    public MenuVO update(Long id, MenuCreateDTO dto) {
        SysMenu menu = menuMapper.selectById(id);
        if (menu == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "菜单不存在");
        }

        if (dto.getParentId() != null) menu.setParentId(dto.getParentId());
        if (dto.getCode() != null) menu.setCode(dto.getCode());
        if (dto.getLabel() != null) menu.setLabel(dto.getLabel());
        if (dto.getIcon() != null) menu.setIcon(dto.getIcon());
        if (dto.getPath() != null) menu.setPath(dto.getPath());
        if (dto.getSort() != null) menu.setSort(dto.getSort());
        if (dto.getVisible() != null) menu.setVisible(dto.getVisible());
        if (dto.getType() != null) menu.setType(MenuType.normalize(dto.getType(), null));
        menuMapper.updateById(menu);

        return toVO(menu);
    }

    @Override
    @AuditLog(action = "DELETE_MENU", actionLabel = "删除菜单", targetType = "menu", targetId = "#id")
    public void delete(Long id) {
        SysMenu menu = menuMapper.selectById(id);
        if (menu == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "菜单不存在");
        }

        // 检查是否有子菜单
        Long childCount = menuMapper.selectCount(
                new LambdaQueryWrapper<SysMenu>().eq(SysMenu::getParentId, id)
        );
        if (childCount > 0) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "存在子菜单，无法删除");
        }

        // 删除角色-菜单关联
        roleMenuMapper.delete(
                new LambdaQueryWrapper<SysRoleMenu>().eq(SysRoleMenu::getMenuId, id)
        );
        menuMapper.deleteById(id);
    }

    private List<MenuVO> buildTree(List<MenuVO> menus, Long parentId) {
        List<MenuVO> tree = new ArrayList<>();
        for (MenuVO menu : menus) {
            if (parentId.equals(Long.valueOf(menu.getParentId()))) {
                List<MenuVO> children = buildTree(menus, Long.valueOf(menu.getId()));
                menu.setChildren(children.isEmpty() ? null : children);
                tree.add(menu);
            }
        }
        return tree;
    }

    private MenuVO toVO(SysMenu menu) {
        return MenuVO.builder()
                .id(String.valueOf(menu.getId()))
                .parentId(String.valueOf(menu.getParentId()))
                .code(menu.getCode())
                .label(menu.getLabel())
                .icon(menu.getIcon())
                .path(menu.getPath())
                .sort(menu.getSort())
                .visible(menu.getVisible())
                .type(menu.getType())
                .createdAt(menu.getCreatedAt())
                .updatedAt(menu.getUpdatedAt())
                .build();
    }
}
