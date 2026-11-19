package com.free.knowledge.parser;

/**
 * 文档来源格式。
 * <p>
 * 所有解析器最终都输出规范 Markdown，格式只用于选择解析器与记录来源。
 */
public enum DocumentFormat {

    MARKDOWN,
    TEXT,
    PDF,
    DOCX,
    CONFLUENCE_STORAGE,
    /** 单张图片（png / jpeg / bmp / tiff），只能靠 OCR 提正文 */
    IMAGE
}
