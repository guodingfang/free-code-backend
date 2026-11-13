package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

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
}
