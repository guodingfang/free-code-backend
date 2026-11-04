package com.free.system.model.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 日志视图对象
 */
@Data
@Builder
public class LogVO {

    private String id;
    /** 操作人用户 ID（字符串化，前端按字符串处理） */
    private String operatorId;
    private String operator;
    private String action;
    private String actionLabel;
    private String targetType;
    private String targetId;
    private String detail;
    private String ip;
    private LocalDateTime createdAt;
}
