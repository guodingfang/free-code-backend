package com.free.page.model.vo;

import lombok.Builder;
import lombok.Data;

/**
 * 公开变量视图（已剔除 moduleIds / description / 时间戳等内部字段）。
 * <p>
 * value 按既定决策原样返回，不要把密钥放进变量值。
 */
@Data
@Builder
public class PublicVariableVO {

    private String id;
    private String code;
    private String name;
    private String valueType;
    private Object value;
    private Integer status;
}
