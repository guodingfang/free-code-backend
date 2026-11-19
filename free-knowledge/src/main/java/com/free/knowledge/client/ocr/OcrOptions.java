package com.free.knowledge.client.ocr;

/**
 * 单张图片的识别参数。
 *
 * @param lang       语言，默认来自 {@code knowledge.ocr.lang}
 * @param returnBbox 是否要行级坐标；不要坐标时上游可以少传数据
 */
public record OcrOptions(String lang, boolean returnBbox) {

    public static OcrOptions of(String lang) {
        return new OcrOptions(lang, true);
    }
}
