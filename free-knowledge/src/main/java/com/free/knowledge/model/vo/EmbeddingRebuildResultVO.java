package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@Schema(description = "embedding 重建结果")
public class EmbeddingRebuildResultVO {

    private Long jobId;

    /** 本次扫描到的待处理切块数 */
    private Integer scanned;

    /** 成功写入 Qdrant 的切块数 */
    private Integer embedded;

    /** 失败的切块数（不影响其余批次） */
    private Integer failed;

    private Integer dimension;

    private Long latencyMs;

    /** 没有待处理切块、或部分失败时的说明 */
    private String message;
}
