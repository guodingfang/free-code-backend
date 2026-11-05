package com.free.page.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
@Schema(description = "创建数据源参数")
public class DataSourceCreateDTO {

    @NotBlank(message = "数据源编码不能为空")
    @Schema(description = "数据源编码", example = "getUserInfo")
    private String code;

    @NotBlank(message = "数据源名称不能为空")
    @Schema(description = "数据源名称", example = "获取用户信息")
    private String name;

    @Schema(description = "所属模块ID列表（可空；空=不归属任何模块）")
    private List<Long> moduleIds;

    @Schema(description = "状态 0-禁用 1-启用", example = "1")
    private Integer status;

    @Schema(description = "数据源类型", example = "rest")
    private String sourceType;

    @Schema(description = "请求URL", example = "https://api.example.com/user")
    private String url;

    @Schema(description = "请求方法", example = "GET")
    private String method;

    @Schema(description = "请求头")
    private Map<String, Object> headers;

    @Schema(description = "请求参数")
    private Map<String, Object> params;

    @Schema(description = "请求体")
    private Map<String, Object> body;

    @Schema(description = "响应映射配置")
    private Map<String, Object> result;

    @Schema(description = "Mock数据")
    private Object mockData;

    @Schema(description = "拦截器配置")
    private Object interceptors;

    @Schema(description = "数据契约：request / responseData 样例与字段类型，按环境可用 valueByEnv 覆盖")
    private Object contract;
}
