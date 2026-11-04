package com.free.system.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.validation.UpdateGroup;
import com.free.system.model.dto.ResetPwdDTO;
import com.free.system.model.dto.UserCreateDTO;
import com.free.system.model.dto.UserListDTO;
import com.free.system.model.dto.UserUpdateDTO;
import com.free.system.model.vo.UserVO;
import com.free.system.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "用户管理", description = "用户的增删改查、重置密码")
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @Operation(summary = "用户列表", description = "分页查询用户列表，支持按关键词/状态/角色筛选")
    @PostMapping("/list")
    public R<PageResult<UserVO>> list(@RequestBody UserListDTO dto) {
        return R.ok(userService.list(dto.getPage(), dto.getPageSize(), dto.getKeyword(), dto.getStatus(), dto.getRoleId()));
    }

    @Operation(summary = "新建用户", description = "创建新用户并关联角色")
    @PostMapping("/create")
    public R<UserVO> create(@Valid @RequestBody UserCreateDTO dto) {
        return R.ok(userService.create(dto));
    }

    @Operation(summary = "用户详情", description = "根据 ID 查询用户详情")
    @GetMapping("/detail")
    public R<UserVO> detail(@RequestParam Long id) {
        return R.ok(userService.getById(id));
    }

    @Operation(summary = "更新用户", description = "更新用户信息和角色关联")
    @PostMapping("/update")
    public R<UserVO> update(@Validated(UpdateGroup.class) @RequestBody UserUpdateDTO dto) {
        return R.ok(userService.update(dto.getId(), dto));
    }

    @Operation(summary = "删除用户", description = "逻辑删除用户")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        userService.delete(dto.getId());
        return R.ok();
    }

    @Operation(summary = "重置密码", description = "管理员重置指定用户的密码")
    @PostMapping("/reset-password")
    public R<Void> resetPassword(@Valid @RequestBody ResetPwdDTO dto) {
        userService.resetPassword(dto.getId(), dto);
        return R.ok();
    }
}
