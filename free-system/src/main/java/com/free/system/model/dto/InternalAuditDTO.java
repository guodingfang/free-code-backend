package com.free.system.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
@Schema(description = "内部审计日志写入")
public class InternalAuditDTO {

    @NotBlank(message = "action 不能为空")
    private String action;
    private String actionLabel;
    private String targetType;
    private String targetId;
    private String detail;
    private Long operatorId;
    private String operator;
    private String ip;
}
