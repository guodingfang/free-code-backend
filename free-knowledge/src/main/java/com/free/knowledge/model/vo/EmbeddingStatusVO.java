package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
@Schema(description = "embedding 配置与切块向量化状态")
public class EmbeddingStatusVO {

    @Schema(description = "总开关是否打开")
    private boolean enabled;

    @Schema(description = "总开关打开且配置了 base-url")
    private boolean configured;

    @Schema(description = "配置的 embedding 模型")
    private String model;

    @Schema(description = "配置的向量维度")
    private int dimension;

    @Schema(description = "未删除的切块总数")
    private long chunkTotal;

    @Schema(description = "embedding_status=embedded 的切块数")
    private long embedded;

    @Schema(description = "embedding_status=pending 的切块数")
    private long pending;

    @Schema(description = "embedding_status=failed 的切块数")
    private long failed;

    @Schema(description = "embedding_status=none 的切块数")
    private long none;

    @Schema(description = "定时增量向量化是否开启")
    private boolean autoEnabled;

    @Schema(description = "自动任务轮询间隔（秒）")
    private long autoIntervalSeconds;

    @Schema(description = "本实例最近一次自动任务开始时间；无记录为 null")
    private LocalDateTime lastAutoRunAt;

    @Schema(description = "最近一次自动任务扫描的切块数")
    private Integer lastAutoScanned;

    @Schema(description = "最近一次自动任务成功写入 Qdrant 的切块数")
    private Integer lastAutoEmbedded;

    @Schema(description = "最近一次自动任务失败的切块数")
    private Integer lastAutoFailed;

    @Schema(description = "最近一次自动任务说明；无异常为 null")
    private String lastAutoMessage;
}
