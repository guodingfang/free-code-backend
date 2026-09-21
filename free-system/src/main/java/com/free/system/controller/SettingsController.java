package com.free.system.controller;

import com.free.common.core.R;
import com.free.system.model.entity.SysSettings;
import com.free.system.service.SettingsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "系统设置", description = "站点名称、主题、语言等全局配置")
@RestController
@RequestMapping("/api/system")
@RequiredArgsConstructor
public class SettingsController {

    private final SettingsService settingsService;

    @Operation(summary = "读取系统设置", description = "获取当前系统设置信息")
    @GetMapping
    public R<SysSettings> getSettings() {
        return R.ok(settingsService.get());
    }

    @Operation(summary = "保存系统设置", description = "更新系统设置")
    @PostMapping
    public R<SysSettings> saveSettings(@RequestBody SysSettings settings) {
        return R.ok(settingsService.update(settings));
    }
}
