package com.free.page.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.validation.UpdateGroup;
import com.free.page.model.dto.DataSourceCreateDTO;
import com.free.page.model.dto.DataSourceUpdateDTO;
import com.free.page.model.dto.GenericListDTO;
import com.free.page.model.vo.DataSourceVO;
import com.free.page.service.DataSourceService;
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

@Tag(name = "数据源管理", description = "API 数据源配置，定义接口请求方式和响应映射")
@RestController
@RequestMapping("/api/dataSources")
@RequiredArgsConstructor
public class DataSourceController {

    private final DataSourceService service;

    @Operation(summary = "数据源列表", description = "分页查询数据源，支持按模块筛选")
    @PostMapping("/list")
    public R<PageResult<DataSourceVO>> list(@RequestBody GenericListDTO dto) {
        return R.ok(service.list(dto.getPage(), dto.getPageSize(), dto.getKeyword(), dto.getModuleId(), dto.getModuleIds()));
    }

    @Operation(summary = "新建数据源", description = "创建新数据源配置")
    @PostMapping("/create")
    public R<DataSourceVO> create(@Valid @RequestBody DataSourceCreateDTO dto) {
        return R.ok(service.create(dto));
    }

    @Operation(summary = "数据源详情", description = "根据 ID 查询数据源详情")
    @GetMapping("/detail")
    public R<DataSourceVO> getById(@RequestParam Long id) {
        return R.ok(service.getById(id));
    }

    @Operation(summary = "更新数据源", description = "更新数据源配置")
    @PostMapping("/update")
    public R<DataSourceVO> update(@Validated(UpdateGroup.class) @RequestBody DataSourceUpdateDTO dto) {
        return R.ok(service.update(dto));
    }

    @Operation(summary = "删除数据源", description = "逻辑删除数据源")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        service.delete(dto.getId());
        return R.ok();
    }
}
