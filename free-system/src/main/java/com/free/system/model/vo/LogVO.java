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
    private String operator;
    private String action;
    private String actionLabel;
    private String targetType;
    private String targetId;
    private String detail;
    private String ip;
    private LocalDateTime createdAt;
}
