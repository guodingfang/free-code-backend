package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 数据源视图对象
 */
@Data
@Builder
public class DataSourceVO {

    private String id;
    private String code;
    private String name;
    private List<Long> moduleIds;
    private Integer status;
    private String sourceType;
    private String url;
    private String method;
    private Map<String, Object> headers;
    private Map<String, Object> params;
    private Map<String, Object> body;
    private Map<String, Object> result;
    private Object mockData;
    private Object interceptors;
    private Object contract;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
