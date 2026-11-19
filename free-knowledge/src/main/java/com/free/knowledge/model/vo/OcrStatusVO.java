package com.free.knowledge.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * OCR 可用性（只读探测，供前端决定是否放开图片 / 扫描件入口）。
 * <p>
 * 与 Confluence 的 status 同构：不返回任何凭据，不触发识别。
 */
@Data
@Schema(description = "OCR 可用性")
public class OcrStatusVO {

    @Schema(description = "总开关 knowledge.ocr.enabled")
    private boolean enabled;

    @Schema(description = "已配置 base-url")
    private boolean configured;

    @Schema(description = "free-ocr /health 探测是否就绪；探测失败不影响本接口返回")
    private boolean reachable;

    @Schema(description = "引擎名，如 rapidocr")
    private String engine;

    @Schema(description = "引擎版本；取不到为 unknown")
    private String version;

    @Schema(description = "模型名，如 pp-ocrv4")
    private String model;

    @Schema(description = "不可用原因（脱敏，可直接展示）；可用时为 null")
    private String reason;

    @Schema(description = "单文档 OCR 页数上限")
    private int maxPages;

    @Schema(description = "同步返回的最大页数，超过需要异步")
    private int maxSyncPages;

    @Schema(description = "单张图片字节上限")
    private long maxImageBytes;

    @Schema(description = "低于该平均置信度的页会标记待校对")
    private double minConfidence;

    @Schema(description = "PDF 渲染 DPI")
    private int dpi;

    @Schema(description = "是否在正文里插入页标记")
    private boolean pageMarkers;
}
