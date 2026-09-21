package com.free.system.service;

import com.free.system.model.dto.MenuCreateDTO;
import com.free.system.model.vo.MenuVO;

import java.util.List;

/**
 * 菜单服务
 */
public interface MenuService {

    /**
     * 菜单列表（支持按角色筛选）
     */
    List<MenuVO> list(Long roleId);

    /**
     * 完整菜单树
     */
    List<MenuVO> tree();

    /**
     * 菜单详情
     */
    MenuVO getById(Long id);

    /**
     * 新建菜单
     */
    MenuVO create(MenuCreateDTO dto);

    /**
     * 更新菜单
     */
    MenuVO update(Long id, MenuCreateDTO dto);

    /**
     * 删除菜单（软删）
     */
    void delete(Long id);
}
