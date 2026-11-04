package com.free.page.service;

import com.free.page.model.vo.ComponentConfigVO;

import java.util.List;

/**
 * 编辑器组件面板视图。
 * <p>
 * 只服务于 {@code GET /api/pages/bootstrap} 的 {@code componentConfigs} 字段；
 * 组件管理走 {@code /api/components/*}，不再对外暴露组件配置接口。
 */
public interface ComponentConfigService {

    List<ComponentConfigVO> list();
}
