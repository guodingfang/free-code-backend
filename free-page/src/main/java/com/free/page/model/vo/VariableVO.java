package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 变量视图对象
 */
@Data
@Builder
public class VariableVO {

    private String id;
    private String code;
    private String name;
    private List<Long> moduleIds;
    private String valueType;
    private Object value;
    private String description;
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
