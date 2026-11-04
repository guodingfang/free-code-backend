package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 编辑器组件面板项（{@code /api/pages/bootstrap} 的 {@code componentConfigs}）。
 * <p>
 * 组件已统一存 {@code pg_component}，这里做字段投影，保持编辑器原有契约：
 * <ul>
 *   <li>{@code type}  = PgComponent.code（PageSchema element.type）</li>
 *   <li>{@code category} = system / composite / business</li>
 *   <li>{@code source} = system / custom（由类别折算，保留前端旧判断）</li>
 *   <li>{@code disabled} = status != 1</li>
 *   <li>{@code defaultConfig} = MongoDB schema.config</li>
 * </ul>
 * 整份描述符不进 bootstrap，需要时调 {@code GET /api/components/detail?id=}。
 */
@Data
@Builder
public class ComponentConfigVO {

    private String id;

    /** 组件类型编码，对应 PageSchema element.type */
    private String type;

    /** 组件类别：system / composite / business */
    private String category;

    /** 兼容旧字段：system / custom */
    private String source;

    private String name;

    private String groupName;

    /** 组件图标：图标名或 URL */
    private String icon;

    private Integer sort;

    /** 0=可用，1=禁用（由 status 折算） */
    private Integer disabled;

    private List<String> childTypes;

    /** 兼容旧字段：默认配置（= MongoDB schema.config） */
    private Object defaultConfig;
}
