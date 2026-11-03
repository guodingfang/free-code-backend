package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 公开字典视图（已剔除 moduleIds / remark / 时间戳等内部字段）。
 */
@Data
@Builder
public class PublicDictVO {

    private String id;
    private String dictType;
    private String dictTypeName;
    private List<Map<String, String>> items;
}
