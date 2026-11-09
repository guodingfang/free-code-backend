package com.free.page.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.UserContext;
import com.free.common.validation.UpdateGroup;
import com.free.page.model.dto.ComponentCreateDTO;
import com.free.page.model.dto.ComponentImportDTO;
import com.free.page.model.dto.ComponentListDTO;
import com.free.page.model.dto.ComponentUpdateDTO;
import com.free.page.model.entity.PgComponent;
import com.free.page.model.vo.ComponentCatalogVO;
import com.free.page.model.vo.ComponentImportResultVO;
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

import java.util.List;

@Tag(name = "组件资产管理", description = "自定义组件注册和配置，content 大 JSON 存 MongoDB")
@RestController
@RequestMapping("/api/components")
@RequiredArgsConstructor
public class ComponentController {

    private final ComponentService service;

    @Operation(summary = "组件精简目录",
            description = "返回已启用组件的 type/name/group/source/desc/childTypes，供 Plan 生成选型；"
                    + "withSchema=1 时附带 system/business 描述符。moduleId 为契约预留参数，当前不参与过滤")
    @GetMapping("/catalog")
    public R<List<ComponentCatalogVO>> catalog(
            @RequestParam(required = false) Long moduleId,
            @RequestParam(required = false) Integer withSchema) {
        return R.ok(service.catalog(moduleId, withSchema));
    }

    @Operation(summary = "组件列表",
            description = "分页查询组件。type 支持 system/composite/business 精确筛选，不传返回全部类别；"
                    + "groupName 按面板分组精确筛选；status 支持草稿/发布等状态；"
                    + "includeContent=1 时返回 composite 的 content 子树快照；"
                    + "includeSchema=1 时返回 system/business 的 schema 描述符（供知识域同步契约，编辑器不需要）")
    @PostMapping("/list")
    public R<PageResult<PgComponent>> list(@RequestBody ComponentListDTO dto) {
        return R.ok(service.list(dto.getPage(), dto.getPageSize(), dto.getKeyword(), dto.getType(),
                dto.getGroupName(), dto.getStatus(), dto.getIncludeContent(), dto.getIncludeSchema()));
    }

    @Operation(summary = "批量导入组件",
            description = "按 code upsert；system/business 必须带 schema（整份前端描述符），"
                    + "composite 可带 content。整批在同一事务内，任一项失败全部回滚")
    @PostMapping("/import")
    public R<ComponentImportResultVO> importComponents(@Valid @RequestBody ComponentImportDTO dto) {
        return R.ok(service.importComponents(dto, UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "新建组件", description = "注册新组件资产")
    @PostMapping("/create")
    public R<PgComponent> create(@Valid @RequestBody ComponentCreateDTO dto) {
        return R.ok(service.create(dto, UserContext.getUserId(), UserContext.getUsername()));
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
