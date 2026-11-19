package com.free.knowledge.model.document;

/**
 * 一页的 OCR 结果。
 * <p>
 * 只承载「这一页识别出了什么」，不承载文档级信息；页级元数据在 P2 会一并写进
 * Mongo {@code rq_doc_contents.pages}，供低置信度校对与页码溯源。
 *
 * @param pageNo        页码，从 1 开始；单张图片固定为 1
 * @param text          规范化后的正文（Markdown 安全）
 * @param confidence    该页平均置信度，0–1
 * @param lowConfidence 低于阈值或字符数过少，只做提示不阻断入库
 * @param width         像素宽
 * @param height        像素高
 * @param engine        实际引擎名
 * @param model         实际模型名
 */
public record OcrPage(int pageNo, String text, double confidence, boolean lowConfidence,
                      int width, int height, String engine, String model) {

    public boolean blank() {
        return text == null || text.isBlank();
    }
}
