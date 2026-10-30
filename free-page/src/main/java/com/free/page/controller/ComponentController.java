package com.free.page.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.validation.UpdateGroup;
import com.free.page.model.dto.ComponentCreateDTO;
import com.free.page.model.dto.ComponentListDTO;
import com.free.page.model.dto.ComponentUpdateDTO;
import com.free.page.model.entity.PgComponent;
import com.free.page.service.ComponentService;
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

@Tag(name = "组件资产管理", description = "自定义组件注册和配置，content 大 JSON 存 MongoDB")
@RestController
@RequestMapping("/api/components")
@RequiredArgsConstructor
public class ComponentController {

    private final ComponentService service;

    @Operation(summary = "组件列表",
            description = "分页查询组件资产，支持按模块、状态筛选；includeContent=1 时返回 content 子树快照")
    @PostMapping("/list")
    public R<PageResult<PgComponent>> list(@RequestBody ComponentListDTO dto) {
        return R.ok(service.list(dto.getPage(), dto.getPageSize(), dto.getKeyword(), dto.getModuleId(),
                dto.getStatus(), dto.getIncludeContent()));
    }

    @Operation(summary = "新建组件", description = "注册新组件资产")
    @PostMapping
    public R<PgComponent> create(@Valid @RequestBody ComponentCreateDTO dto) {
        return R.ok(service.create(dto));
    }

    @Operation(summary = "组件详情", description = "根据 ID 查询组件详情")
    @GetMapping("/detail")
    public R<PgComponent> getById(@RequestParam Long id) {
        return R.ok(service.getById(id));
    }

    @Operation(summary = "更新组件", description = "更新组件资产配置")
    @PostMapping("/update")
    public R<PgComponent> update(@Validated(UpdateGroup.class) @RequestBody ComponentUpdateDTO dto) {
        return R.ok(service.update(dto.getId(), dto));
    }

    @Operation(summary = "删除组件", description = "逻辑删除组件资产")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        service.delete(dto.getId());
        return R.ok();
    }
}
