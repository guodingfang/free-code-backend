package com.free.system.service;

import com.free.system.model.entity.SysSettings;

/**
 * 系统设置服务
 */
public interface SettingsService {

    /**
     * 读取设置
     */
    SysSettings get();

    /**
     * 更新设置
     */
    SysSettings update(SysSettings settings);
}
