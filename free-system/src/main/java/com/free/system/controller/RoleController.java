package com.free.system.controller;

import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.validation.UpdateGroup;
import com.free.system.model.dto.RoleCreateDTO;
import com.free.system.model.dto.RoleListDTO;
import com.free.system.model.dto.RoleUpdateDTO;
import com.free.system.model.vo.RoleVO;
import com.free.system.service.RoleService;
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

import java.util.List;

@Tag(name = "角色管理", description = "角色的增删改查")
@RestController
@RequestMapping("/api/roles")
@RequiredArgsConstructor
public class RoleController {

    private final RoleService roleService;

    @Operation(summary = "角色列表", description = "查询角色列表，支持关键词搜索")
    @PostMapping("/list")
    public R<List<RoleVO>> list(@RequestBody RoleListDTO dto) {
        return R.ok(roleService.list(dto.getKeyword()));
    }

    @Operation(summary = "新建角色", description = "创建新角色并关联菜单权限")
    @PostMapping("/create")
    public R<RoleVO> create(@Valid @RequestBody RoleCreateDTO dto) {
        return R.ok(roleService.create(dto));
    }

    @Operation(summary = "角色详情", description = "根据 ID 查询角色详情")
    @GetMapping("/detail")
    public R<RoleVO> detail(@RequestParam Long id) {
        return R.ok(roleService.getById(id));
    }

    @Operation(summary = "更新角色", description = "更新角色信息和菜单关联")
    @PostMapping("/update")
    public R<RoleVO> update(@Validated(UpdateGroup.class) @RequestBody RoleUpdateDTO dto) {
        return R.ok(roleService.update(dto.getId(), dto));
    }

    @Operation(summary = "删除角色", description = "逻辑删除角色，被用户引用时拒绝删除")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        roleService.delete(dto.getId());
        return R.ok();
    }
}
