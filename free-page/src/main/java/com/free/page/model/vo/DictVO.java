package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 字典视图对象
 */
@Data
@Builder
public class DictVO {

    private String id;
    private String dictType;
    private String dictTypeName;
    private List<Long> moduleIds;
    private List<Map<String, String>> items;
    private String remark;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
