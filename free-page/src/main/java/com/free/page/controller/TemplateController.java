package com.free.page.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.UserContext;
import com.free.common.validation.UpdateGroup;
import com.free.page.model.dto.GenericListDTO;
import com.free.page.model.dto.TemplateCreateDTO;
import com.free.page.model.dto.TemplateCreatePageDTO;
import com.free.page.model.dto.TemplateUpdateDTO;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.TemplateVO;
import com.free.page.service.TemplateService;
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

@Tag(name = "模板管理", description = "页面模板的创建、编辑、删除，以及从模板创建页面")
@RestController
@RequestMapping("/api/templates")
@RequiredArgsConstructor
public class TemplateController {

    private final TemplateService templateService;

    @Operation(summary = "模板列表", description = "分页查询模板列表")
    @PostMapping("/list")
    public R<PageResult<TemplateVO>> list(@RequestBody GenericListDTO dto) {
        return R.ok(templateService.list(dto.getPage(), dto.getPageSize(), dto.getKeyword()));
    }

    @Operation(summary = "新建模板", description = "创建新模板，可携带 schema")
    @PostMapping("/create")
    public R<TemplateVO> create(@Valid @RequestBody TemplateCreateDTO dto) {
        return R.ok(templateService.create(dto, UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "模板详情", description = "根据 ID 查询模板详情，含 schema")
    @GetMapping("/detail")
    public R<TemplateVO> getById(@RequestParam Long id) {
        return R.ok(templateService.getById(id));
    }

    @Operation(summary = "更新模板", description = "更新模板信息和 schema")
    @PostMapping("/update")
    public R<TemplateVO> update(@Validated(UpdateGroup.class) @RequestBody TemplateUpdateDTO dto) {
        return R.ok(templateService.update(dto.getId(), dto));
    }

    @Operation(summary = "删除模板", description = "逻辑删除模板")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        templateService.delete(dto.getId());
        return R.ok();
    }

    @Operation(summary = "从模板创建页面", description = "基于模板 schema 创建新页面")
    @PostMapping("/create-page")
    public R<PageMetaVO> createPage(@Valid @RequestBody TemplateCreatePageDTO dto) {
        return R.ok(templateService.createPage(dto.getId(), dto.getName(),
                UserContext.getUserId(), UserContext.getUsername()));
    }
}
