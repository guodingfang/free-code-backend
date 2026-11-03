package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.Map;

/**
 * 公开数据源视图（已剔除 moduleIds / 时间戳等内部字段）。
 * <p>
 * headers 与 interceptors 在装配时做敏感键脱敏；
 * params / body / result / mockData 按既定决策原样返回，不要在这些字段里存放凭据。
 */
@Data
@Builder
public class PublicDataSourceVO {

    private String id;
    private String code;
    private String name;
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
}
