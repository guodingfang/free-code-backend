package com.free.system.service.impl;

import com.free.system.aspect.AuditLog;
import com.free.system.mapper.SysSettingsMapper;
import com.free.system.model.entity.SysSettings;
import com.free.system.service.SettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class SettingsServiceImpl implements SettingsService {

    private final SysSettingsMapper settingsMapper;

    @Override
    public SysSettings get() {
        SysSettings settings = settingsMapper.selectById(1);
        if (settings == null) {
            // 初始化默认设置
            settings = new SysSettings();
            settings.setId(1);
            settings.setSiteName("Free Code 低代码平台");
            settings.setTheme("light");
            settings.setLanguage("zh-CN");
            settingsMapper.insert(settings);
        }
        return settings;
    }

    @Override
    @AuditLog(action = "UPDATE_SETTINGS", actionLabel = "更新系统设置", targetType = "settings", targetId = "1")
    public SysSettings update(SysSettings settings) {
        SysSettings existing = get();
        if (settings.getSiteName() != null) existing.setSiteName(settings.getSiteName());
        if (settings.getLogo() != null) existing.setLogo(settings.getLogo());
        if (settings.getFooter() != null) existing.setFooter(settings.getFooter());
        if (settings.getEnableRegister() != null) existing.setEnableRegister(settings.getEnableRegister());
        if (settings.getEnableReview() != null) existing.setEnableReview(settings.getEnableReview());
        if (settings.getTheme() != null) existing.setTheme(settings.getTheme());
        if (settings.getLanguage() != null) existing.setLanguage(settings.getLanguage());
        if (settings.getIcp() != null) existing.setIcp(settings.getIcp());
        existing.setUpdatedAt(LocalDateTime.now());
        settingsMapper.updateById(existing);
        return existing;
    }
}
