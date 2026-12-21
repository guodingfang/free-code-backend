package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

/** 菜单所属模块的展示信息。 */
@Data
@Builder
public class PublishedMenuModuleVO {

    private String id;
    private String slug;
    private String name;
}
