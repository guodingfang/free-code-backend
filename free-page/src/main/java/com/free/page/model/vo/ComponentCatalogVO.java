package com.free.page.model.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 组件精简目录（P1 Plan 阶段的上下文输入）。
 * <p>
 * 只包含选型需要的「类型 + 语义 + 可组合约束」，默认不带描述符；
 * {@code withSchema=1} 时才附带 system/business 的整份 schema。
 * 字段名与 free-ai 的 {@code componentCatalog} 契约保持一致（type/name/group/source/desc/useWhen）。
 */
@Data
@Builder
public class ComponentCatalogVO {

    /** 组件 code，对应 PageSchema element.type */
    private String type;

    private String name;

    /** 编辑器组件面板分组 */
    private String group;

    /** 组件类别：system / composite / business */
    private String source;

    /** 面向模型的语义描述（当前取组件 description） */
    private String desc;

    /** 适用场景；P1 人工补全前为 null */
    private String useWhen;

    /** 允许包含的子组件类型 */
    private List<String> childTypes;

    /** 仅 withSchema=1 且 system/business 组件返回 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Map<String, Object> schema;
}
