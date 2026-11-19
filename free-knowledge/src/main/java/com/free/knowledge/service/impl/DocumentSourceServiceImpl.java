package com.free.knowledge.service.impl;

import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.confluence.ConfluenceClient;
import com.free.knowledge.client.yuque.YuqueClient;
import com.free.knowledge.client.yuque.YuqueMarkdownNormalizer;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.model.command.DocumentImportCommand;
import com.free.knowledge.model.dto.ConfluenceImportDTO;
import com.free.knowledge.model.dto.DocumentUploadDTO;
import com.free.knowledge.model.vo.ConfluenceStatusVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;
import com.free.knowledge.parser.DocumentParseResult;
import com.free.knowledge.parser.DocumentParserRegistry;
import com.free.knowledge.parser.ParseInput;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.DocumentSourceService;
import com.free.knowledge.service.support.KnowledgeConstants;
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
        DocumentParseResult parsed = parserRegistry.parse(input);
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
        return documentService.importMarkdown(command, userId, username);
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
