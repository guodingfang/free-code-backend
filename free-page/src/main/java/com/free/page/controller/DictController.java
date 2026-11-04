package com.free.page.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.validation.UpdateGroup;
import com.free.page.model.dto.DictCreateDTO;
import com.free.page.model.dto.DictListDTO;
import com.free.page.model.dto.DictUpdateDTO;
import com.free.page.model.vo.DictVO;
import com.free.page.service.DictService;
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

@Tag(name = "字典管理", description = "数据字典配置，用于下拉选项等场景")
@RestController
@RequestMapping("/api/dicts")
@RequiredArgsConstructor
public class DictController {

    private final DictService service;

    @Operation(summary = "字典列表", description = "分页查询字典，支持按模块、字典类型筛选")
    @PostMapping("/list")
    public R<PageResult<DictVO>> list(@RequestBody DictListDTO dto) {
        String dictType = dto.getDictType() != null ? dto.getDictType() : dto.getCode();
        return R.ok(service.list(dto.getPage(), dto.getPageSize(), dto.getKeyword(),
                dto.getModuleId(), dto.getModuleIds(), dictType));
    }

    @Operation(summary = "新建字典", description = "创建新字典")
    @PostMapping("/create")
    public R<DictVO> create(@Valid @RequestBody DictCreateDTO dto) {
        return R.ok(service.create(dto));
    }

    @Operation(summary = "字典详情", description = "根据 ID 查询字典详情")
    @GetMapping("/detail")
    public R<DictVO> getById(@RequestParam Long id) {
        return R.ok(service.getById(id));
    }

    @Operation(summary = "更新字典", description = "更新字典配置")
    @PostMapping("/update")
    public R<DictVO> update(@Validated(UpdateGroup.class) @RequestBody DictUpdateDTO dto) {
        return R.ok(service.update(dto));
    }

    @Operation(summary = "删除字典", description = "逻辑删除字典")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        service.delete(dto.getId());
        return R.ok();
    }
}
