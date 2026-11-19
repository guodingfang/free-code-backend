package com.free.knowledge.parser.impl;

import com.free.common.constant.ResultCode;
import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseException;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParser;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.service.OcrService;
import com.free.knowledge.service.support.PdfInspector;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 扫描件 PDF 的兜底解析器：整篇逐页渲染后 OCR。
 * <p>
 * 与 {@link PdfDocumentParser} 同格式、排在它后面（{@link #order()} = 10）：
 * 数字 PDF 由文本层解析器直接返回，只有它抛 1200（无文本层）时注册表才回退到这里。
 * 逐页混合（只 OCR 空白页）留到 P3，先把「扫描件能不能入库」跑通。
 */
@Component
@RequiredArgsConstructor
public class PdfOcrDocumentParser implements DocumentParser {

    public static final String PARSER_ID = "pdf-ocr";

    private final OcrService ocrService;

    @Override
    public DocumentFormat format() {
        return DocumentFormat.PDF;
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
    public int order() {
        return 10;
    }

    @Override
    public boolean supports(ParseInput input) {
        return input.origin() == ParseInput.Origin.UPLOAD && "pdf".equals(input.extension());
    }

    @Override
    public DocumentParseResult parse(ParseInput input) {
        if (!ocrService.isConfigured()) {
            throw new DocumentParseException(ResultCode.OCR_UNAVAILABLE.getCode(),
                    "未提取到正文（可能是扫描件），且 OCR 未启用或未配置"
                            + "（knowledge.ocr.enabled / KNOWLEDGE_OCR_BASE_URL）");
        }
        // 同步上限只约束同步路径：超过时引导调用方改用异步任务，
        // 而不是让请求在这里等上几分钟再被网关掐断
        int maxSyncPages = ocrService.maxSyncPages();
        PdfInspector.PdfInspection inspection = PdfInspector.inspect(input.content());
        if (maxSyncPages > 0 && inspection.readable()
                && inspection.pageCount() > maxSyncPages) {
            throw DocumentParseException.invalid(
                    "扫描件共 " + inspection.pageCount() + " 页，超过同步处理上限（" + maxSyncPages
                            + " 页）；请改用异步导入（上传时 async=true），或拆分文档后重试");
        }
        List<OcrPage> pages = ocrService.recognizePdf(input.content(), null);
        String markdown = ocrService.markdown(pages);
        if (markdown.isBlank()) {
            throw DocumentParseException.empty(
                    "未识别到正文（OCR 结果为空），可能是扫描质量过低或页面为空白");
        }
        List<String> warnings = new ArrayList<>();
        long lowConfidencePages = pages.stream().filter(OcrPage::lowConfidence).count();
        if (lowConfidencePages > 0) {
            warnings.add("有 " + lowConfidencePages + "/" + pages.size()
                    + " 页 OCR 置信度偏低，建议人工校对");
        }
        return new DocumentParseResult(markdown, format(), parserId(), parserVersion(),
                null, warnings);
    }
}
