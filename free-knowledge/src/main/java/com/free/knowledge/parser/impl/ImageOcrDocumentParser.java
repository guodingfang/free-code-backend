package com.free.knowledge.parser.impl;

import com.free.common.constant.ResultCode;
import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseException;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParser;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.parser.support.ImageFormats;
import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.service.OcrService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 单张图片解析器：png / jpeg / bmp / tiff → OCR → 规范 Markdown。
 * <p>
 * 图片本身没有文本层，因此没有「文本优先」的回退路径；OCR 未配置时直接返回 1203，
 * 让前端把图片入口置灰，而不是给一个「文件损坏」的误导提示。
 */
@Component
@RequiredArgsConstructor
public class ImageOcrDocumentParser implements DocumentParser {

    public static final String PARSER_ID = "image-ocr";

    private final OcrService ocrService;

    @Override
    public DocumentFormat format() {
        return DocumentFormat.IMAGE;
    }

    @Override
    public String parserId() {
        return PARSER_ID;
    }

    @Override
    public String parserVersion() {
        return ocrService.parserVersion(PARSER_ID);
    }

    @Override
    public boolean supports(ParseInput input) {
        return input.origin() == ParseInput.Origin.UPLOAD
                && ImageFormats.isImageExtension(input.extension());
    }

    @Override
    public DocumentParseResult parse(ParseInput input) {
        if (!ocrService.isConfigured()) {
            throw new DocumentParseException(ResultCode.OCR_UNAVAILABLE.getCode(),
                    "OCR 未启用或未配置，暂不支持图片上传"
                            + "（knowledge.ocr.enabled / KNOWLEDGE_OCR_BASE_URL）");
        }
        OcrPage page = ocrService.recognizeImage(input.content(), 1);
        if (page.blank()) {
            throw DocumentParseException.empty(
                    "未识别到正文（OCR 结果为空），请确认图片清晰度，或改用可复制文本的文件格式");
        }
        List<String> warnings = new ArrayList<>();
        if (page.lowConfidence()) {
            warnings.add(String.format("OCR 置信度偏低（%.2f），建议人工校对", page.confidence()));
        }
        return new DocumentParseResult(page.text(), format(), parserId(), parserVersion(),
                null, warnings);
    }
}
