package com.free.knowledge.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.free.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 知识域持久化任务队列（rq_task）。
 * <p>
 * rq_job 记录执行历史，本表负责任务排队、租约、重试与取消。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("rq_task")
public class RqTask extends BaseEntity {

    public static final String STATUS_QUEUED = "queued";
    public static final String STATUS_RUNNING = "running";
    public static final String STATUS_SUCCEEDED = "succeeded";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_CANCELLED = "cancelled";

    private String taskType;
    private Long bizId;
    private Long moduleId;
    private String payloadJson;
    private String status;
    private Integer priority;
    private Integer attempts;
    private Integer maxAttempts;
    private LocalDateTime nextRunAt;
    private String leaseOwner;
    private LocalDateTime leaseUntil;
    private String lastError;
    private Integer progress;
    private String stage;
    private Integer cancelRequested;
    private String idempotencyKey;
    private Long createdBy;
    private String operator;
    private LocalDateTime finishedAt;
}
