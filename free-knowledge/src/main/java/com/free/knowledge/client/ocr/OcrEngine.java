package com.free.knowledge.client.ocr;

import java.util.List;

/**
 * OCR 引擎 SPI。
 * <p>
 * 当前实现是调用独立 Python 服务 {@code free-ocr} 的 {@link HttpOcrEngine}；
 * 换成云 OCR / 其它网关时只需新增实现，解析层与入库链路不变。
 * <p>
 * 实现必须把「未启用 / 未配置」映射为 1203、「上游失败」映射为 1204，
 * 不要让异常落到 5000；也不要把上游原始响应或凭据写进日志。
 */
public interface OcrEngine {

    /** 总开关是否打开 */
    boolean isEnabled();

    /** 总开关打开且配置了可用的 base-url */
    boolean isConfigured();

    /**
     * 引擎信息（引擎名 / 版本 / 模型），用于展示与 parserVersion。
     * <p>
     * 允许失败：取不到时返回配置里的 engine 名与 unknown，不得抛异常。
     */
    OcrEngineInfo info();

    /** 探测存活；只读、短超时，允许失败 */
    OcrHealth health();

    /**
     * 识别一张图片。
     *
     * @param image       图片字节（jpeg/png/bmp/tiff）
     * @param imageFormat 图片格式，与字节内容一致
     * @param options     语言、是否返回坐标等
     * @throws com.free.common.exception.BusinessException 1203 未配置 / 1204 上游失败
     */
    OcrResult recognize(byte[] image, String imageFormat, OcrOptions options);

    /** 引擎展示名，未配置时返回配置值 */
    default String displayName() {
        return info().engine();
    }

    /** 行级结果 */
    record OcrLine(String text, double confidence, List<Integer> box) {

        public OcrLine {
            box = box == null ? List.of() : List.copyOf(box);
        }
    }

    /**
     * 单次识别结果。
     *
     * @param text       识别出的正文（保留引擎换行）
     * @param confidence 平均置信度，0–1
     * @param lines      行级结果；引擎未返回时为空
     * @param engine     实际引擎名
     * @param model      实际模型名
     * @param durationMs 上游耗时
     */
    record OcrResult(String text, double confidence, List<OcrLine> lines,
                     String engine, String model, long durationMs) {

        public OcrResult {
            lines = lines == null ? List.of() : List.copyOf(lines);
        }
    }

    /**
     * 引擎信息。
     *
     * @param engineVersion 取不到时为 {@code unknown}
     */
    record OcrEngineInfo(String engine, String engineVersion, String model) {

        public static OcrEngineInfo unknown(String fallbackEngine) {
            return new OcrEngineInfo(
                    fallbackEngine == null || fallbackEngine.isBlank() ? "unknown" : fallbackEngine,
                    "unknown",
                    "unknown");
        }
    }

    /**
     * 存活探测结果。
     *
     * @param reason 不可达原因（脱敏、可直接展示）
     */
    record OcrHealth(boolean reachable, String status, String engine, String model, String reason) {

        public static OcrHealth unreachable(String reason) {
            return new OcrHealth(false, "unreachable", null, null, reason);
        }
    }
}
