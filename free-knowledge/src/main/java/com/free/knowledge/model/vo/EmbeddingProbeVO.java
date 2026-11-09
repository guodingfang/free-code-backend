package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@Schema(description = "embedding 可用性探测结果")
public class EmbeddingProbeVO {

    @Schema(description = "总开关是否打开")
    private boolean enabled;

    @Schema(description = "是否配置了 base-url")
    private boolean configured;

    @Schema(description = "本次真实调用是否成功")
    private boolean available;

    @Schema(description = "配置的 embedding 模型")
    private String model;

    @Schema(description = "实际返回的向量维度；失败时为 null")
    private Integer dimension;

    @Schema(description = "本次调用耗时（毫秒）")
    private long latencyMs;

    @Schema(description = "失败原因或维度不一致提示；成功且维度一致时为 null")
    private String message;
}
