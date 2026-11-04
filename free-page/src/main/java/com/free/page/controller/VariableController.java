package com.free.page.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.validation.UpdateGroup;
import com.free.page.model.dto.GenericListDTO;
import com.free.page.model.dto.VariableCreateDTO;
import com.free.page.model.dto.VariableUpdateDTO;
import com.free.page.model.vo.VariableVO;
import com.free.page.service.VariableService;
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

@Tag(name = "变量管理", description = "全局变量配置，支持多种值类型")
@RestController
@RequestMapping("/api/variables")
@RequiredArgsConstructor
public class VariableController {

    private final VariableService service;

    @Operation(summary = "变量列表", description = "分页查询变量，支持按模块筛选")
    @PostMapping("/list")
    public R<PageResult<VariableVO>> list(@RequestBody GenericListDTO dto) {
        return R.ok(service.list(dto.getPage(), dto.getPageSize(), dto.getKeyword(), dto.getModuleId(), dto.getModuleIds()));
    }

    @Operation(summary = "新建变量", description = "创建新变量")
    @PostMapping("/create")
    public R<VariableVO> create(@Valid @RequestBody VariableCreateDTO dto) {
        return R.ok(service.create(dto));
    }

    @Operation(summary = "变量详情", description = "根据 ID 查询变量详情")
    @GetMapping("/detail")
    public R<VariableVO> getById(@RequestParam Long id) {
        return R.ok(service.getById(id));
    }

    @Operation(summary = "更新变量", description = "更新变量配置")
    @PostMapping("/update")
    public R<VariableVO> update(@Validated(UpdateGroup.class) @RequestBody VariableUpdateDTO dto) {
        return R.ok(service.update(dto));
    }

    @Operation(summary = "删除变量", description = "逻辑删除变量")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        service.delete(dto.getId());
        return R.ok();
    }
}
