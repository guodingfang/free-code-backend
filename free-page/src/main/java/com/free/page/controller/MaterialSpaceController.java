package com.free.page.controller;

import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.UserContext;
import com.free.page.model.dto.MaterialSpaceCreateDTO;
import com.free.page.model.dto.MaterialSpaceListDTO;
import com.free.page.model.dto.MaterialSpaceUpdateDTO;
import com.free.page.model.vo.MaterialSpaceVO;
import com.free.page.service.MaterialSpaceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "物料空间管理", description = "物料的一级容器：项目 / 团队 / 公共素材")
@RestController
@RequestMapping("/api/materials/spaces")
@RequiredArgsConstructor
public class MaterialSpaceController {

    private final MaterialSpaceService service;

    @Operation(summary = "空间列表", description = "返回所有未删除空间（默认空间置顶），并带各空间有效物料数量")
    @PostMapping("/list")
    public R<List<MaterialSpaceVO>> list(@RequestBody(required = false) MaterialSpaceListDTO dto) {
        return R.ok(service.list(dto));
    }

    @Operation(summary = "新建空间", description = "登录用户可创建；owner 默认为创建人；code 可空自动生成")
    @PostMapping("/create")
    public R<MaterialSpaceVO> create(@Valid @RequestBody MaterialSpaceCreateDTO dto) {
        return R.ok(service.create(dto, UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "空间详情", description = "根据 ID 查询空间与物料数量")
    @GetMapping("/detail")
    public R<MaterialSpaceVO> detail(@RequestParam Long id) {
        return R.ok(service.detail(id));
    }

    @Operation(summary = "更新空间", description = "仅空间所有者或 admin 可操作")
    @PostMapping("/update")
    public R<MaterialSpaceVO> update(@Valid @RequestBody MaterialSpaceUpdateDTO dto) {
        return R.ok(service.update(dto, UserContext.getUserId(), UserContext.getUsername()));
    }

    @Operation(summary = "删除空间", description = "仅所有者或 admin；默认空间不可删；空间内还有物料时返回 1102")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        service.delete(dto.getId(), UserContext.getUserId(), UserContext.getUsername());
        return R.ok();
    }
}
