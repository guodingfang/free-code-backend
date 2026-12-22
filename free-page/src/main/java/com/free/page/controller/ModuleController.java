package com.free.page.controller;

import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.RequirePerm;
import com.free.common.validation.UpdateGroup;
import com.free.page.model.dto.ModuleCreateDTO;
import com.free.page.model.dto.ModuleMaterialSpacesDTO;
import com.free.page.model.dto.ModuleStyleSetsDTO;
import com.free.page.model.dto.ModuleUpdateDTO;
import com.free.page.model.vo.ModuleVO;
import com.free.page.service.ModuleService;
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

@Tag(name = "模块管理", description = "页面模块的增删改查，用于组织页面和资源")
@RestController
@RequestMapping("/api/modules")
@RequiredArgsConstructor
public class ModuleController {

    private final ModuleService moduleService;

    @Operation(summary = "模块列表", description = "查询所有模块")
    @PostMapping("/list")
    public R<List<ModuleVO>> list() {
        return R.ok(moduleService.list());
    }

    @Operation(summary = "新建模块", description = "创建新模块")
    @PostMapping("/create")
    public R<ModuleVO> create(@Valid @RequestBody ModuleCreateDTO dto) {
        return R.ok(moduleService.create(dto));
    }

    @Operation(summary = "模块详情", description = "根据 ID 查询模块详情")
    @GetMapping("/detail")
    public R<ModuleVO> getById(@RequestParam Long id) {
        return R.ok(moduleService.getById(id));
    }

    @Operation(summary = "更新模块", description = "更新模块信息")
    @RequirePerm("module:update")
    @PostMapping("/update")
    public R<ModuleVO> update(@Validated(UpdateGroup.class) @RequestBody ModuleUpdateDTO dto) {
        return R.ok(moduleService.update(dto.getId(), dto));
    }

    @Operation(summary = "设置模块关联的物料空间",
            description = "全量替换模块的关联空间；spaceIds 为空数组表示解除全部关联；"
                    + "默认空间不可关联（1200）；空间不存在（1001）；返回更新后的模块（含 materialSpaceIds）")
    @RequirePerm("module:update")
    @PostMapping("/material-spaces")
    public R<ModuleVO> setMaterialSpaces(@Valid @RequestBody ModuleMaterialSpacesDTO dto) {
        return R.ok(moduleService.setMaterialSpaces(dto.getModuleId(), dto.getSpaceIds()));
    }

    @Operation(summary = "设置模块关联的样式集",
            description = "全量替换模块的 styleSetIds（原子；顺序即优先级，越靠后越高）；"
                    + "样式集不存在（1100）；返回更新后的模块（含 styleSetIds）")
    @RequirePerm("module:update")
    @PostMapping("/style-sets")
    public R<ModuleVO> setStyleSets(@Valid @RequestBody ModuleStyleSetsDTO dto) {
        return R.ok(moduleService.setStyleSets(dto.getModuleId(), dto.getStyleSetIds()));
    }

    @Operation(summary = "删除模块", description = "逻辑删除模块")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        moduleService.delete(dto.getId());
        return R.ok();
    }
}
