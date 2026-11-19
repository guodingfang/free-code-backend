package com.free.ai.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 参考图（不返回二进制，图片走 {@code GET /api/ai/images/raw}）。
 */
@Data
@Schema(description = "AI 参考图")
public class AiImageVO {

    @Schema(description = "图片 id，在 imageIds 里引用")
    private String imageId;

    private String filename;

    @Schema(description = "image/png 或 image/jpeg（以文件内容为准）")
    private String contentType;

    @Schema(description = "字节数")
    private Long size;

    private Integer width;

    private Integer height;

    @Schema(description = "过期时间；过期后引用该图会返回 1100")
    private LocalDateTime expiresAt;
}
