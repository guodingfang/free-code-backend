package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 模块页面菜单（渲染器父应用左侧菜单）。
 * <p>
 * 只暴露页面名称与访问路径，不包含 schema / 接口 / 变量等任何页面内容。
 */
@Data
@Builder
public class PublishedMenuVO {

    private PublishedMenuModuleVO module;
    private List<PublishedMenuPageVO> pages;
}
