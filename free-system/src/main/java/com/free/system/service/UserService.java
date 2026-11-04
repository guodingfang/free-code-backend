package com.free.system.service;

import com.free.common.core.PageResult;
import com.free.system.model.dto.ResetPwdDTO;
import com.free.system.model.dto.UserCreateDTO;
import com.free.system.model.dto.UserUpdateDTO;
import com.free.system.model.vo.UserNameVO;
import com.free.system.model.vo.UserVO;

import java.util.List;

/**
 * 用户服务
 */
public interface UserService {

    /**
     * 用户列表（分页）
     */
    PageResult<UserVO> list(Integer page, Integer pageSize, String keyword, Integer status, Long roleId);

    /**
     * 新建用户
     */
    UserVO create(UserCreateDTO dto);

    /**
     * 用户详情
     */
    UserVO getById(Long id);

    /**
     * 更新用户
     */
    UserVO update(Long id, UserCreateDTO dto);

    /**
     * 删除用户（软删）
     */
    void delete(Long id);

    /**
     * 重置密码
     */
    void resetPassword(Long id, ResetPwdDTO dto);

    /**
     * 按用户 ID 批量查询展示名称（内部接口使用）。
     * 已删除用户不返回，由调用方回退到名称快照。
     */
    List<UserNameVO> namesByIds(List<Long> ids);
}
