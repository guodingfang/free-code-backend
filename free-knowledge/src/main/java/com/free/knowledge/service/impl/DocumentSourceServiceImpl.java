package com.free.knowledge.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.confluence.ConfluenceClient;
import com.free.knowledge.client.yuque.YuqueClient;
import com.free.knowledge.client.yuque.YuqueMarkdownNormalizer;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.command.DocumentImportCommand;
import com.free.knowledge.model.command.DocumentStagingCommand;
import com.free.knowledge.model.command.OcrVersionMeta;
import com.free.knowledge.model.dto.ConfluenceImportDTO;
import com.free.knowledge.model.dto.DocumentOcrPayload;
import com.free.knowledge.model.dto.DocumentUploadDTO;
import com.free.knowledge.model.dto.TaskEnqueueDTO;
import com.free.knowledge.model.vo.ConfluenceStatusVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;
import com.free.knowledge.model.vo.TaskVO;
import com.free.knowledge.parser.DocumentFormat;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParserRegistry;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.DocumentSourceService;
import com.free.knowledge.service.OcrService;
import com.free.knowledge.service.OriginalFileStore;
import com.free.knowledge.service.TaskService;
import com.free.knowledge.service.support.KnowledgeConstants;
import com.free.knowledge.service.support.PdfInspector;
import com.free.knowledge.service.support.TaskTypes;
import com.free.knowledge.util.HashUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 文件上传编排：解析（事务外）→ 统一入库。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentSourceServiceImpl implements DocumentSourceService {

    private static final int MAX_SOURCE_REF = 255;

    private final DocumentParserRegistry parserRegistry;
    private final DocumentService documentService;
    private final ConfluenceClient confluenceClient;
    private final YuqueMarkdownNormalizer yuqueNormalizer;
    private final KnowledgeProperties properties;
    private final OcrService ocrService;
    private final OriginalFileStore originalFileStore;
    private final TaskService taskService;
    private final ObjectMapper objectMapper;

    @Override
    public ImportResultVO upload(MultipartFile file, DocumentUploadDTO dto, Long userId, String username) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "上传文件不能为空");
        }
        long maxBytes = properties.getUpload().getMaxFileBytes();
        if (maxBytes > 0 && file.getSize() > maxBytes) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "文件超过上限 " + (maxBytes / 1024 / 1024) + "MB");
        }
        String fileName = sanitizeFileName(file.getOriginalFilename());
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "读取上传文件失败");
        }
        if (bytes.length == 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "上传文件不能为空");
        }
        if (maxBytes > 0 && bytes.length > maxBytes) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "文件超过上限 " + (maxBytes / 1024 / 1024) + "MB");
        }

        ParseInput input = ParseInput.upload(bytes, fileName, file.getContentType());
        DocumentFormat format = parserRegistry.detect(input);
        OcrMode ocrMode = OcrMode.parse(dto.getOcr());
        String parserId = parserIdOf(format);

        if (format == DocumentFormat.IMAGE && ocrMode == OcrMode.OFF) {
            throw new BusinessException(ResultCode.OCR_UNAVAILABLE,
                    "图片只能通过 OCR 提取正文，当前请求指定 ocr=off");
        }
        if (shouldRunAsync(format, ocrMode, dto, bytes)) {
            return enqueueOcrTask(input, format, ocrMode, dto, bytes, fileName, userId, username);
        }

        String forcedParser = ocrMode == OcrMode.FORCE ? parserId : null;
        DocumentParseResult parsed = parserRegistry.parse(input, forcedParser);
        String title = resolveTitle(dto, parsed, fileName);
        List<String> tags = splitTags(dto.getTags());

        DocumentImportCommand command = new DocumentImportCommand(
                dto.getDocumentId(),
                title,
                dto.getModuleId(),
                dto.getDocType(),
                tags,
                dto.getSensitivity(),
                parsed.markdown(),
                parsed.parserId(),
                parsed.parserVersion(),
                KnowledgeConstants.SOURCE_UPLOAD,
                fileName,
                null,
                HashUtils.sha256(bytes).substring(0, 16),
                true);
        ImportResultVO result = documentService.importMarkdown(command, userId, username);
        // 同步走 OCR 的文档也要存原件，否则「查看原页」只有异步大文件可用 ——
        // 而图片和 ≤maxSyncPages 的扫描件全走同步，等于最常用的场景看不了原页。
        attachOriginalForSyncOcr(parsed.parserId(), format, bytes, fileName,
                input.mediaType(), result, properties);
        return result;
    }

    /**
     * 同步 OCR 路径补写原件与页数。
     * <p>
     * 失败只告警：原件是增强能力，不能因为存不下就让用户重新上传一次。
     */
    private void attachOriginalForSyncOcr(String parserId, DocumentFormat format, byte[] bytes,
                                          String fileName, String contentType,
                                          ImportResultVO result, KnowledgeProperties config) {
        if (result == null || result.getDocumentId() == null || result.getVersion() == null
                || result.getVersion() <= 0) {
            return;
        }
        if (!isOcrParser(parserId) || !config.getOcr().isStoreOriginal()) {
            return;
        }
        try {
            int pageCount = format == DocumentFormat.IMAGE
                    ? 1
                    : PdfInspector.inspect(bytes).pageCount();
            OriginalFileStore.StoredOriginal stored = originalFileStore.store(
                    bytes, fileName, contentType, result.getDocumentId(), result.getVersion());
            documentService.attachOcrMeta(result.getDocumentId(), result.getVersion(),
                    new OcrVersionMeta(pageCount > 0 ? pageCount : null,
                            stored.ref(), stored.size(), stored.sha256()));
            result.setPageCount(pageCount > 0 ? pageCount : null);
        } catch (RuntimeException e) {
            log.warn("同步 OCR 文档补写原件失败（不影响入库）: documentId={}, error={}",
                    result.getDocumentId(), e.getMessage());
        }
    }

    private boolean isOcrParser(String parserId) {
        return parserId != null && parserId.endsWith("-ocr");
    }

    /** OCR 模式：auto 走「文本层优先」，force 跳过文本层，off 完全禁用 */
    enum OcrMode {
        AUTO, FORCE, OFF;

        static OcrMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return AUTO;
            }
            return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "force" -> FORCE;
                case "off" -> OFF;
                case "auto" -> AUTO;
                default -> throw new BusinessException(ResultCode.PARAM_ERROR,
                        "ocr 只接受 auto / force / off，当前值：" + raw);
            };
        }
    }

    private String parserIdOf(DocumentFormat format) {
        return switch (format) {
            case PDF -> "pdf-ocr";
            case IMAGE -> "image-ocr";
            default -> null;
        };
    }

    /**
     * 是否走异步：只有「确实需要 OCR」且「页数超过同步上限」或调用方显式要求时才入队。
     * <p>
     * 数字 PDF、Markdown、DOCX 永远同步 —— 它们不需要 OCR，异步只会让用户多等一次轮询。
     */
    private boolean shouldRunAsync(DocumentFormat format, OcrMode ocrMode,
                                   DocumentUploadDTO dto, byte[] bytes) {
        if (!properties.getOcr().isAsyncEnabled()) {
            return false;
        }
        boolean explicitlyAsync = Boolean.TRUE.equals(dto.getAsync());
        boolean needsOcr = switch (format) {
            case IMAGE -> true;
            case PDF -> {
                PdfInspector.PdfInspection inspection = PdfInspector.inspect(bytes);
                // 加密 / 损坏的 PDF 交给同步路径报具体错误，不浪费一次入队
                if (!inspection.readable() || inspection.encrypted()) {
                    yield false;
                }
                yield ocrMode == OcrMode.FORCE || !inspection.hasTextLayer();
            }
            default -> false;
        };
        if (!needsOcr) {
            return false;
        }
        if (explicitlyAsync) {
            return true;
        }
        if (format == DocumentFormat.IMAGE) {
            return false;
        }
        int maxSync = Math.max(properties.getOcr().getMaxSyncPages(), 1);
        return PdfInspector.inspect(bytes).pageCount() > maxSync;
    }

    /**
     * 异步 OCR：存原件 → 建暂存文档 → 入队 {@code document_ocr} → 立刻返回 taskId。
     * <p>
     * 正文稍后由 {@code DocumentOcrTaskHandler} 补齐；在这之前文档是 draft、version=0，
     * 列表可见但不可检索。
     */
    private ImportResultVO enqueueOcrTask(ParseInput input, DocumentFormat format, OcrMode ocrMode,
                                          DocumentUploadDTO dto, byte[] bytes, String fileName,
                                          Long userId, String username) {
        if (!ocrService.isConfigured()) {
            throw new BusinessException(ResultCode.OCR_UNAVAILABLE,
                    "OCR 未启用或未配置（knowledge.ocr.enabled / KNOWLEDGE_OCR_BASE_URL），"
                            + "无法异步处理扫描件与图片");
        }
        if (!properties.getOcr().isStoreOriginal()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "异步 OCR 需要保存原件（knowledge.ocr.store-original=true）");
        }
        String sha16 = HashUtils.sha256(bytes).substring(0, 16);
        List<String> tags = splitTags(dto.getTags());
        String title = resolveStagingTitle(dto, fileName);

        Long documentId = dto.getDocumentId();
        if (documentId == null) {
            documentId = documentService.createStaging(new DocumentStagingCommand(
                    title, dto.getModuleId(), dto.getDocType(), tags, dto.getSensitivity(),
                    KnowledgeConstants.SOURCE_UPLOAD, fileName, null, sha16), userId, username);
        } else {
            // 追加到已有文档：确认存在，标题沿用原标题（与同步路径一致）
            String existingTitle = documentService.getTitle(documentId);
            if (existingTitle != null && !existingTitle.isBlank()) {
                title = existingTitle;
            }
        }

        OriginalFileStore.StoredOriginal stored = originalFileStore.store(
                bytes, fileName, input.mediaType(), documentId, null);

        DocumentOcrPayload payload = new DocumentOcrPayload(
                documentId, stored.ref(), stored.size(), stored.sha256(),
                fileName, input.mediaType(), parserIdOf(format),
                properties.getOcr().getLang(), properties.getOcr().getDpi(),
                properties.getOcr().isPageMarkers(),
                title, dto.getDocType(), dto.getSensitivity(), tags, dto.getModuleId());

        TaskEnqueueDTO enqueue = new TaskEnqueueDTO();
        enqueue.setTaskType(TaskTypes.DOCUMENT_OCR);
        enqueue.setBizId(documentId);
        enqueue.setModuleId(dto.getModuleId());
        enqueue.setPayload(objectMapper.valueToTree(payload));
        // 同一份文件重复提交同一文档时复用已有任务，避免重复识别
        enqueue.setIdempotencyKey("ocr:" + documentId + ":" + stored.sha256());
        TaskVO task = taskService.enqueue(enqueue, userId, username);

        ImportResultVO vo = new ImportResultVO();
        vo.setDocumentId(documentId);
        vo.setCode("DOC-" + documentId);
        vo.setVersion(0);
        vo.setCharCount(0);
        vo.setHeadingCount(0);
        vo.setChunkCount(0);
        vo.setIngestStatus(KnowledgeConstants.INGEST_PENDING);
        vo.setSourceType(KnowledgeConstants.SOURCE_UPLOAD);
        vo.setSourceRef(fileName);
        vo.setSourceVersion(sha16);
        vo.setUnchanged(false);
        vo.setPageCount(null);
        vo.setTaskId(task.getId());
        vo.setOcrPending(true);
        log.info("已入队 OCR 任务: documentId={}, taskId={}, bytes={}, format={}",
                documentId, task.getId(), bytes.length, format);
        return vo;
    }

    private String resolveStagingTitle(DocumentUploadDTO dto, String fileName) {
        if (dto.getTitle() != null && !dto.getTitle().isBlank()) {
            return dto.getTitle().trim();
        }
        if (dto.getDocumentId() != null) {
            String existing = documentService.getTitle(dto.getDocumentId());
            if (existing != null && !existing.isBlank()) {
                return existing.trim();
            }
        }
        String base = stripExtension(fileName);
        return base.isBlank() || "upload".equals(base) ? "未命名文档" : base;
    }

    @Override
    public ImportResultVO importConfluencePage(ConfluenceImportDTO dto, Long userId, String username) {
        // 先识别「语雀 / 飞书 / Notion」等非 Confluence 链接，给出可执行的提示，
        // 避免用户先拿到「Confluence 未启用」这类与链接本身无关的错误。
        confluenceClient.rejectUnsupportedSource(dto.getPageUrl());
        confluenceClient.requireConfigured();
        String pageId = dto.getPageId() != null && !dto.getPageId().isBlank()
                ? dto.getPageId().trim()
                : confluenceClient.extractPageId(dto.getPageUrl());
        if (!pageId.matches("\\d{1,32}")) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "pageId 必须是纯数字（1–32 位），当前值：" + abbreviate(pageId));
        }
        ConfluenceClient.PageFetchResult fetched = confluenceClient.fetchPage(pageId);
        if (!fetched.success()) {
            throw new BusinessException(ResultCode.CONFLUENCE_UPSTREAM, fetched.error());
        }
        return importConfluencePage(fetched.page(), dto.getModuleId(), dto.getDocType(),
                dto.getTags(), dto.getSensitivity(), true, userId, username);
    }

    @Override
    public ImportResultVO importConfluencePage(ConfluenceClient.ConfluencePage page, Long moduleId,
                                               String docType, List<String> tags, String sensitivity,
                                               boolean recordJob, Long userId, String username) {
        ParseInput input = ParseInput.confluence(page.storage(), page.pageId(), page.title());
        DocumentParseResult parsed = parserRegistry.parse(input);
        String title = page.title() != null && !page.title().isBlank()
                ? page.title().trim()
                : parsed.titleHint();
        if (title == null || title.isBlank()) {
            title = "Confluence " + page.pageId();
        }
        SourceDocumentRef existing = documentService.findSource(
                KnowledgeConstants.SOURCE_CONFLUENCE, page.pageId());
        DocumentImportCommand command = new DocumentImportCommand(
                existing == null ? null : existing.documentId(),
                title,
                moduleId,
                docType,
                splitTags(tags),
                sensitivity,
                parsed.markdown(),
                parsed.parserId(),
                parsed.parserVersion(),
                KnowledgeConstants.SOURCE_CONFLUENCE,
                page.pageId(),
                page.spaceKey(),
                page.version() > 0 ? String.valueOf(page.version()) : null,
                recordJob);
        return documentService.importMarkdown(command, userId, username);
    }

    @Override
    public ImportResultVO importYuqueDoc(YuqueClient.DocSummary doc, String namespace,
                                         String markdown, Long moduleId, String docType,
                                         List<String> tags, String sensitivity, boolean recordJob,
                                         Long userId, String username) {
        if (doc == null || !StringUtils.hasText(doc.docId())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "语雀文档缺少 docId");
        }
        if (!StringUtils.hasText(namespace)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "语雀 namespace 不能为空");
        }
        // 语雀正文里带 <font>/<br/>/:::info，必须先清洗再入库：
        // 否则标签会进入标题大纲与 chunk 路径，<br/> 还会拆散 Markdown 表格行。
        String normalized = yuqueNormalizer.normalize(markdown);
        String title = doc.title() == null || doc.title().isBlank()
                ? "语雀 " + doc.docId()
                : doc.title().trim();
        // 标题本身也可能带内联标签，单独清洗一次
        title = yuqueNormalizer.normalize(title).replaceAll("\\s+", " ").trim();
        if (title.isBlank()) {
            title = "语雀 " + doc.docId();
        }
        if (title.length() > MAX_SOURCE_REF) {
            title = title.substring(0, MAX_SOURCE_REF);
        }

        SourceDocumentRef existing = documentService.findSource(
                KnowledgeConstants.SOURCE_YUQUE, doc.docId());
        DocumentImportCommand command = new DocumentImportCommand(
                existing == null ? null : existing.documentId(),
                title,
                moduleId,
                docType,
                splitTags(tags),
                sensitivity,
                normalized,
                YuqueMarkdownNormalizer.PARSER_ID,
                YuqueMarkdownNormalizer.PARSER_VERSION,
                KnowledgeConstants.SOURCE_YUQUE,
                doc.docId(),
                namespace.trim(),
                StringUtils.hasText(doc.contentUpdatedAt()) ? doc.contentUpdatedAt().trim() : null,
                recordJob);
        return documentService.importMarkdown(command, userId, username);
    }

    @Override
    public ConfluenceStatusVO confluenceStatus() {
        ConfluenceClient.ConfluenceStatus status = confluenceClient.status();
        ConfluenceStatusVO vo = new ConfluenceStatusVO();
        vo.setEnabled(status.enabled());
        vo.setConfigured(status.configured());
        vo.setReason(status.reason());
        vo.setBaseUrlHost(status.baseUrlHost());
        vo.setAllowedHosts(status.allowedHosts());
        return vo;
    }

    private String resolveTitle(DocumentUploadDTO dto, DocumentParseResult parsed, String fileName) {
        if (dto.getTitle() != null && !dto.getTitle().isBlank()) {
            return dto.getTitle().trim();
        }
        // 追加版本时优先保留原标题：只更新内容不应意外改标题。
        if (dto.getDocumentId() != null) {
            String existing = documentService.getTitle(dto.getDocumentId());
            if (existing != null && !existing.isBlank()) {
                return existing.trim();
            }
        }
        if (parsed.titleHint() != null && !parsed.titleHint().isBlank()) {
            return parsed.titleHint().trim();
        }
        String base = stripExtension(fileName);
        if (!base.isBlank() && !"upload".equals(base)) {
            return base;
        }
        return "未命名文档";
    }

    private String sanitizeFileName(String original) {
        String name = StringUtils.getFilename(StringUtils.cleanPath(
                original == null ? "" : original));
        if (name == null || name.isBlank()) {
            return "upload";
        }
        name = name.replaceAll("[\\p{Cntrl}\"]", "_").trim();
        if (name.isBlank()) {
            return "upload";
        }
        return name.length() > MAX_SOURCE_REF ? name.substring(name.length() - MAX_SOURCE_REF) : name;
    }

    private String abbreviate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 64 ? value.substring(0, 64) + "…" : value;
    }

    private String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    /**
     * multipart 的重复 part 会绑成 List；单个逗号分隔值在这里拆开。
     * 返回 null 表示调用方未提供 tags，更新已有文档时不覆盖原标签。
     */
    private List<String> splitTags(List<String> rawTags) {
        if (rawTags == null) {
            return null;
        }
        List<String> tags = new ArrayList<>();
        for (String raw : rawTags) {
            if (raw == null) {
                continue;
            }
            for (String part : raw.split("[,，]")) {
                String tag = part.trim();
                if (!tag.isEmpty()) {
                    tags.add(tag);
                }
            }
        }
        return tags;
    }
}
