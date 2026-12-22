package com.free.page.controller;

import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.RequirePerm;
import com.free.common.validation.UpdateGroup;
import com.free.page.model.dto.StyleSetCreateDTO;
import com.free.page.model.dto.StyleSetUpdateDTO;
import com.free.page.model.entity.PgStyleSet;
import com.free.page.service.StyleSetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "样式集管理", description = "设计 Token 样式集，用于主题和样式复用")
@RestController
@RequestMapping("/api/styleSets")
@RequiredArgsConstructor
public class StyleSetController {

    private final StyleSetService service;

    @Operation(summary = "样式集列表", description = "查询所有样式集")
    @PostMapping("/list")
    public R<List<PgStyleSet>> list() {
        return R.ok(service.list());
    }

    @Operation(summary = "新建样式集", description = "创建新样式集")
    @RequirePerm("styleSet:create")
    @PostMapping("/create")
    public R<PgStyleSet> create(@Valid @RequestBody StyleSetCreateDTO dto) {
        return R.ok(service.create(dto));
    }

    @Operation(summary = "样式集详情", description = "根据 ID 查询样式集详情")
    @PostMapping("/detail")
    public R<PgStyleSet> getById(@Valid @RequestBody IdDTO dto) {
        return R.ok(service.getById(dto.getId()));
    }

    @Operation(summary = "更新样式集", description = "更新样式集配置")
    @RequirePerm("styleSet:update")
    @PostMapping("/update")
    public R<PgStyleSet> update(@Validated(UpdateGroup.class) @RequestBody StyleSetUpdateDTO dto) {
        return R.ok(service.update(dto));
    }

    @Operation(summary = "删除样式集", description = "逻辑删除样式集")
    @RequirePerm("styleSet:delete")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        service.delete(dto.getId());
        return R.ok();
    }
}
