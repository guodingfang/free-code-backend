package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
@Schema(description = "任务队列统计")
public class TaskStatsVO {

    private long total;
    private long queued;
    private long running;
    private long succeeded;
    private long failed;
    private long cancelled;

    /** 最早排队任务的计划执行时间 */
    private LocalDateTime oldestQueuedAt;
    /** 最早排队任务已等待秒数 */
    private long oldestQueuedWaitSeconds;
    /** 最近 24 小时完成数 */
    private long succeeded24h;
    /** 最近 24 小时失败数 */
    private long failed24h;
    /** 最近 24 小时失败率（0-100） */
    private double failureRate24h;
}
