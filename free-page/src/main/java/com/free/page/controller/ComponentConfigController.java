package com.free.page.controller;

import com.free.common.core.R;
import com.free.page.model.entity.PgComponentConfig;
import com.free.page.service.ComponentConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "组件配置", description = "系统组件注册表项，控制组件在编辑器中的可用性")
@RestController
@RequestMapping("/api/component-configs")
@RequiredArgsConstructor
public class ComponentConfigController {

    private final ComponentConfigService service;

    @Operation(summary = "组件配置列表", description = "查询所有组件配置")
    @PostMapping("/list")
    public R<List<PgComponentConfig>> list() {
        return R.ok(service.list());
    }

    @Operation(summary = "更新组件配置", description = "更新组件的排序、禁用状态等配置")
    @PostMapping("/update")
    public R<PgComponentConfig> update(@RequestBody PgComponentConfig config) {
        return R.ok(service.update(config.getId(), config));
    }
}
