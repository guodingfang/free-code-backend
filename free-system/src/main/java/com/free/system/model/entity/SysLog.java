package com.free.system.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 审计日志实体
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("sys_log")
public class SysLog extends BaseEntity {

    private String operator;
    /** 操作人用户 ID（逻辑引用 sys_user.id） */
    private Long operatorId;
    private String action;
    private String actionLabel;
    private String targetType;
    private String targetId;
    private String detail;
    private String ip;
}
