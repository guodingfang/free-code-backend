package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/** 菜单所属模块的展示信息。 */
@Data
@Builder
public class PublishedMenuModuleVO {

    private String id;
    private String slug;
    private String name;
    /**
     * 模块关联的样式集 id（有序，越靠后优先级越高）；前端按它给 styleSets 排序，
     * 缺省时按 styleSets 返回顺序。
     */
    private List<String> styleSetIds;
}
