package com.free.system.controller;

import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.validation.UpdateGroup;
import com.free.system.model.dto.MenuCreateDTO;
import com.free.system.model.dto.MenuListDTO;
import com.free.system.model.dto.MenuUpdateDTO;
import com.free.system.model.vo.MenuVO;
import com.free.system.service.MenuService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "菜单管理", description = "菜单/权限点的增删改查")
@RestController
@RequestMapping("/api/menus")
@RequiredArgsConstructor
public class MenuController {

    private final MenuService menuService;

    @Operation(summary = "菜单列表", description = "查询菜单树，支持按角色筛选")
    @PostMapping("/list")
    public R<List<MenuVO>> list(@RequestBody MenuListDTO dto) {
        return R.ok(menuService.list(dto.getRoleId()));
    }

    @Operation(summary = "新建菜单", description = "创建菜单或权限点")
    @PostMapping("/create")
    public R<MenuVO> create(@Valid @RequestBody MenuCreateDTO dto) {
        return R.ok(menuService.create(dto));
    }

    @Operation(summary = "菜单详情", description = "根据 ID 查询菜单详情")
    @GetMapping("/detail")
    public R<MenuVO> detail(@RequestParam Long id) {
        return R.ok(menuService.getById(id));
    }

    @Operation(summary = "更新菜单", description = "更新菜单信息")
    @PostMapping("/update")
    public R<MenuVO> update(@Validated(UpdateGroup.class) @RequestBody MenuUpdateDTO dto) {
        return R.ok(menuService.update(dto.getId(), dto));
    }

    @Operation(summary = "删除菜单", description = "逻辑删除菜单")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        menuService.delete(dto.getId());
        return R.ok();
    }
}
