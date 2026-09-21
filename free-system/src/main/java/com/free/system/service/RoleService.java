package com.free.system.service;

import com.free.system.model.dto.RoleCreateDTO;
import com.free.system.model.vo.RoleVO;

import java.util.List;

/**
 * 角色服务
 */
public interface RoleService {

    /**
     * 角色列表
     */
    List<RoleVO> list(String keyword);

    /**
     * 新建角色
     */
    RoleVO create(RoleCreateDTO dto);

    /**
     * 角色详情
     */
    RoleVO getById(Long id);

    /**
     * 更新角色
     */
    RoleVO update(Long id, RoleCreateDTO dto);


    /**
     * 删除角色（软删，被引用则拒绝）
     */
    void delete(Long id);
}
