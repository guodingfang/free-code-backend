package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 组件批量导入结果。
 */
@Data
@Builder
public class ComponentImportResultVO {

    private Integer total;
    private Integer created;
    private Integer updated;

    private List<Item> items;

    @Data
    @Builder
    public static class Item {
        private String id;
        private String code;
        /** created / updated */
        private String action;
    }
}
