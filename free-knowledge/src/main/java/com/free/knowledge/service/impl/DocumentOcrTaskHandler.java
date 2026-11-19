package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.model.command.DocumentImportCommand;
import com.free.knowledge.model.command.OcrVersionMeta;
import com.free.knowledge.model.document.OcrPage;
import com.free.knowledge.model.dto.DocumentOcrPayload;
import com.free.knowledge.model.entity.RqTask;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.OcrService;
import com.free.knowledge.service.OriginalFileStore;
import com.free.knowledge.service.TaskHandler;
import com.free.knowledge.service.TaskService;
import com.free.knowledge.service.support.KnowledgeConstants;
import com.free.knowledge.service.support.TaskTypes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * {@code document_ocr} 任务处理器：原件 → 逐页 OCR → 带页标记的 Markdown → 追加版本入库。
 * <p>
 * 与同步链路共用 {@code DocumentService.importMarkdown}，不另造一套入库逻辑；
 * 差异只有两点：正文来自异步任务，以及入库后补写页数 / 原件定位。
 * <p>
 * 幂等：任务重试会再次执行，但走的是「追加版本」。若上次已成功写入同一份正文，
 * {@code importMarkdown} 会按 contentHash 命中已有版本并返回 {@code unchanged=true}，不会重复建版本。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentOcrTaskHandler implements TaskHandler {

    private final DocumentService documentService;
    private final OcrService ocrService;
    private final OriginalFileStore originalFileStore;
    private final ObjectMapper objectMapper;
    private final TaskService taskService;

    @Override
    public String taskType() {
        return TaskTypes.DOCUMENT_OCR;
    }

    @Override
    public void execute(RqTask task) throws Exception {
        if (task.getPayloadJson() == null || task.getPayloadJson().isBlank()) {
            throw new IllegalArgumentException("document_ocr 缺少 payload");
        }
        DocumentOcrPayload payload = objectMapper.readValue(task.getPayloadJson(),
                DocumentOcrPayload.class);
        if (payload.documentId() == null) {
            throw new IllegalArgumentException("document_ocr payload 缺少 documentId");
        }
        if (!ocrService.isConfigured()) {
            throw new BusinessException(ResultCode.OCR_UNAVAILABLE,
                    "OCR 未启用或未配置（knowledge.ocr.enabled / KNOWLEDGE_OCR_BASE_URL）");
        }
        byte[] original = originalFileStore.load(payload.originalRef())
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND,
                        "OCR 原件不存在或已被清理: " + payload.originalRef()));

        taskService.updateProgress(task.getId(), 5, "ocr:preparing");
        List<OcrPage> pages = recognize(payload, original, task.getId());
        taskService.updateProgress(task.getId(), 85, "ocr:chunking");

        String markdown = ocrService.markdown(pages);
        if (markdown == null || markdown.isBlank()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "未识别到正文（OCR 结果为空），可能是扫描质量过低或页面为空白");
        }

        String parserId = resolveParserId(payload);
        DocumentImportCommand command = new DocumentImportCommand(
                payload.documentId(),
                payload.title(),
                payload.moduleId(),
                payload.docType(),
                payload.tags(),
                payload.sensitivity(),
                markdown,
                parserId,
                ocrService.parserVersion(parserId),
                KnowledgeConstants.SOURCE_UPLOAD,
                payload.fileName(),
                null,
                payload.originalSha256(),
                true);
        ImportResultVO result = documentService.importMarkdown(command,
                task.getCreatedBy(), task.getOperator());

        documentService.attachOcrMeta(payload.documentId(), result.getVersion(),
                new OcrVersionMeta(pages.size(), payload.originalRef(),
                        payload.originalSize(), payload.originalSha256()));

        long lowConfidence = pages.stream().filter(OcrPage::lowConfidence).count();
        if (lowConfidence > 0) {
            log.info("OCR 任务完成但有低置信度页: documentId={}, pages={}, lowConfidence={}",
                    payload.documentId(), pages.size(), lowConfidence);
        }
        taskService.updateProgress(task.getId(), 98, "ocr:finalizing");
    }

    private List<OcrPage> recognize(DocumentOcrPayload payload, byte[] original, Long taskId) {
        boolean pdf = isPdf(payload);
        if (!pdf) {
            taskService.updateProgress(taskId, 40, "ocr:1/1");
            return List.of(ocrService.recognizeImage(original, 1));
        }
        return ocrService.recognizePdf(original, (done, total) ->
                taskService.updateProgress(taskId, progressOf(done, total),
                        "ocr:" + done + "/" + total));
    }

    /** 5% 准备 + 85% 识别 + 其余交给下游切块，识别阶段内部再按页均分 */
    private int progressOf(int done, int total) {
        if (total <= 0) {
            return 40;
        }
        return 10 + (int) Math.round(70.0 * done / total);
    }

    private boolean isPdf(DocumentOcrPayload payload) {
        String name = payload.fileName() == null ? "" : payload.fileName().toLowerCase();
        String type = payload.contentType() == null ? "" : payload.contentType().toLowerCase();
        return name.endsWith(".pdf") || type.contains("pdf");
    }

    private String resolveParserId(DocumentOcrPayload payload) {
        if (payload.parserId() != null && !payload.parserId().isBlank()) {
            return payload.parserId();
        }
        return isPdf(payload) ? "pdf-ocr" : "image-ocr";
    }
}
