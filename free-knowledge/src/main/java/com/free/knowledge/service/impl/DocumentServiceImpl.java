package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.qdrant.QdrantClient;
import com.free.knowledge.client.system.AuditClient;
import com.free.knowledge.config.KnowledgeProperties;
import com.free.knowledge.convert.DocumentConverter;
import com.free.knowledge.mapper.RqChunkMapper;
import com.free.knowledge.mapper.RqDocumentMapper;
import com.free.knowledge.mapper.RqDocumentVersionMapper;
import com.free.knowledge.model.command.DocumentImportCommand;
import com.free.knowledge.model.command.DocumentStagingCommand;
import com.free.knowledge.model.command.OcrVersionMeta;
import com.free.knowledge.model.document.DocumentContentDoc;
import com.free.knowledge.model.dto.DocumentChunkListDTO;
import com.free.knowledge.model.dto.DocumentImportDTO;
import com.free.knowledge.model.dto.DocumentListDTO;
import com.free.knowledge.model.dto.DocumentReindexDTO;
import com.free.knowledge.model.dto.DocumentUpdateDTO;
import com.free.knowledge.model.dto.DocumentVersionListDTO;
import com.free.knowledge.model.entity.RqChunk;
import com.free.knowledge.model.entity.RqDocument;
import com.free.knowledge.model.entity.RqDocumentVersion;
import com.free.knowledge.model.vo.ChunkVO;
import com.free.knowledge.model.vo.DocumentContentVO;
import com.free.knowledge.model.vo.DocumentDetailVO;
import com.free.knowledge.model.vo.DocumentVO;
import com.free.knowledge.model.vo.DocumentVersionVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.ReindexResultVO;
import com.free.knowledge.model.vo.SourceDocumentRef;
import com.free.knowledge.repository.DocumentContentRepository;
import com.free.knowledge.service.DocLinkService;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.DocumentAclService;
import com.free.knowledge.service.JobService;
import com.free.knowledge.service.MetricSuggestionService;
import com.free.knowledge.service.OriginalFileStore;
import com.free.knowledge.service.support.ChunkTypeClassifier;
import com.free.knowledge.service.support.ContentHash;
import com.free.knowledge.service.support.DocumentSourceFields;
import com.free.knowledge.service.support.KnowledgeConstants;
import com.free.knowledge.service.support.MarkdownChunker;
import com.free.knowledge.service.support.MarkdownParser;
import com.free.knowledge.service.support.MetricLinkSuggester;
import com.free.knowledge.util.HashUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentServiceImpl implements DocumentService {

    private static final int CHUNK_PREVIEW_LIMIT = 200;
    private static final int MAX_TAGS = 20;
    private static final int MAX_TAG_LENGTH = 50;
    private static final int MAX_TITLE_LENGTH = 255;

    private final RqDocumentMapper documentMapper;
    private final RqDocumentVersionMapper versionMapper;
    private final RqChunkMapper chunkMapper;
    private final DocumentContentRepository contentRepository;
    private final MarkdownParser markdownParser;
    private final MarkdownChunker markdownChunker;
    private final ChunkTypeClassifier chunkTypeClassifier;
    private final KnowledgeProperties properties;
    private final JobService jobService;
    private final DocLinkService docLinkService;
    private final DocumentConverter documentConverter;
    private final QdrantClient qdrantClient;
    private final MetricLinkSuggester metricLinkSuggester;
    private final MetricSuggestionService metricSuggestionService;
    private final DocumentAclService documentAclService;
    private final AuditClient auditClient;
    private final OriginalFileStore originalFileStore;

    @Override
    public PageResult<DocumentVO> list(DocumentListDTO dto) {
        int pageNo = dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = dto.getPageSize() != null ? Math.min(Math.max(dto.getPageSize(), 1), 100) : 10;

        String docType = normalizeOptionalEnum(dto.getDocType(), KnowledgeConstants.DOC_TYPES, "docType");
        String status = normalizeOptionalEnum(dto.getStatus(), KnowledgeConstants.DOC_STATUSES, "status");
        String sensitivity = normalizeOptionalEnum(dto.getSensitivity(),
                KnowledgeConstants.SENSITIVITIES, "sensitivity");
        String sourceType = normalizeOptionalEnum(dto.getSourceType(),
                KnowledgeConstants.SOURCE_TYPES, "sourceType");
        String tag = dto.getTag() == null ? null : dto.getTag().trim();

        LambdaQueryWrapper<RqDocument> wrapper = new LambdaQueryWrapper<RqDocument>()
                .like(dto.getKeyword() != null && !dto.getKeyword().isBlank(),
                        RqDocument::getTitle, dto.getKeyword())
                // tags 是 JSON 数组，按单标签精确匹配
                .apply(tag != null && !tag.isBlank(),
                        "JSON_CONTAINS(tags, JSON_QUOTE({0}))", tag)
                .eq(dto.getOwnerId() != null, RqDocument::getOwnerId, dto.getOwnerId())
                .eq(docType != null, RqDocument::getDocType, docType)
                .eq(dto.getModuleId() != null, RqDocument::getModuleId, dto.getModuleId())
                .eq(status != null, RqDocument::getStatus, status)
                .eq(sourceType != null, RqDocument::getSourceType, sourceType)
                .eq(sensitivity != null, RqDocument::getSensitivity, sensitivity)
                .orderByDesc(RqDocument::getUpdatedAt);

        Page<RqDocument> result;
        Long userId = com.free.common.security.UserContext.getUserId();
        if (documentAclService.isAdmin()) {
            result = documentMapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
        } else {
            result = new Page<>(pageNo, pageSize);
            documentMapper.selectVisiblePage(result, dto.getKeyword(), tag, docType,
                    dto.getModuleId(), status, sourceType, sensitivity, dto.getOwnerId(),
                    userId, documentAclService.currentRoleIds());
        }
        Map<Long, RqDocumentVersion> currentVersions = loadCurrentVersions(result.getRecords());
        List<DocumentVO> list = result.getRecords().stream()
                .map(document -> documentConverter.toVO(document, currentVersions.get(document.getId())))
                .toList();
        return PageResult.of(list, result.getTotal());
    }

    @Override
    @Transactional
    public ImportResultVO importDocument(DocumentImportDTO dto, Long userId, String username) {
        return importMarkdown(DocumentImportCommand.manual(dto), userId, username);
    }

    @Override
    @Transactional
    public ImportResultVO importMarkdown(DocumentImportCommand command, Long userId, String username) {
        validateCommand(command);
        String title = command.title().trim();
        String markdown = command.markdown();
        String docType = normalizeEnum(command.docType(), KnowledgeConstants.DOC_TYPES,
                "other", "docType");
        String sensitivity = normalizeEnum(command.sensitivity(), KnowledgeConstants.SENSITIVITIES,
                KnowledgeConstants.SENSITIVITY_INTERNAL, "sensitivity");
        List<String> tags = command.tags() == null ? List.of() : normalizeTags(command.tags());
        String sourceType = normalizeSourceType(command.sourceType());
        String parserId = isBlank(command.parserId()) ? "markdown" : command.parserId().trim();
        String parserVersion = isBlank(command.parserVersion())
                ? MarkdownParser.PARSER_VERSION
                : command.parserVersion().trim();

        MarkdownParser.ParseResult parsed = markdownParser.parse(markdown);
        List<MarkdownChunker.ChunkDraft> drafts = markdownChunker.chunk(title, parsed.blocks());
        if (drafts.isEmpty()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "文档内容为空，无法切块");
        }
        String contentHash = ContentHash.of(markdown, parserVersion, properties.getChunk());

        boolean newDocument = command.documentId() == null;
        RqDocument document;
        int version;
        if (newDocument) {
            long documentId = IdWorker.getId();
            document = new RqDocument();
            document.setId(documentId);
            document.setCode("DOC-" + documentId);
            document.setSourceType(sourceType);
            document.setSourceRef(DocumentSourceFields.trimToNull(command.sourceRef()));
            document.setSourceSpace(DocumentSourceFields.trimToNull(command.sourceSpace()));
            document.setSourceVersion(DocumentSourceFields.trimToNull(command.sourceVersion()));
            document.setStatus(KnowledgeConstants.STATUS_ACTIVE);
            document.setOwnerId(userId);
            document.setOwnerName(username);
            document.setCurrentVersion(0);
            document.setTitle(title);
            document.setModuleId(command.moduleId());
            document.setDocType(docType);
            document.setSensitivity(sensitivity);
            document.setTags(tags);
            documentMapper.insert(document);
            version = 1;
        } else {
            document = requireDocument(command.documentId());
            RqDocumentVersion existing = findVersionByHash(document.getId(), contentHash);
            if (existing != null) {
                // 相同内容重复导入：更新标题与来源追踪，不建版本、不重复切块
                document.setTitle(title);
                DocumentSourceFields.applyTracking(document, command, sourceType);
                DocumentSourceFields.reactivateIfArchived(document);
                documentMapper.updateById(document);
                ImportResultVO unchanged = documentConverter.toImportResult(document, existing);
                unchanged.setUnchanged(true);
                DocumentSourceFields.fillResult(unchanged, document);
                return unchanged;
            }
            document.setTitle(title);
            if (command.moduleId() != null) {
                document.setModuleId(command.moduleId());
            }
            if (!isBlank(command.docType())) {
                document.setDocType(docType);
            }
            if (!isBlank(command.sensitivity())) {
                document.setSensitivity(sensitivity);
            }
            if (command.tags() != null) {
                document.setTags(tags);
            }
            DocumentSourceFields.applyTracking(document, command, sourceType);
            DocumentSourceFields.reactivateIfArchived(document);
            version = safeInt(document.getCurrentVersion()) + 1;
        }

        Long jobId = command.recordJob()
                ? jobService.begin(KnowledgeConstants.JOB_INGEST, document.getId(),
                        userId, username, document.getModuleId(), null)
                : null;
        long start = System.currentTimeMillis();
        try {
            RqDocumentVersion documentVersion = new RqDocumentVersion();
            documentVersion.setDocumentId(document.getId());
            documentVersion.setVersion(version);
            documentVersion.setContentHash(contentHash);
            documentVersion.setCharCount(markdown.length());
            documentVersion.setHeadingCount(parsed.headingCount());
            documentVersion.setChunkCount(drafts.size());
            documentVersion.setParserVersion(parserVersion);
            documentVersion.setChunkerVersion(MarkdownChunker.CHUNKER_VERSION);
            documentVersion.setIngestStatus(KnowledgeConstants.INGEST_PENDING);
            documentVersion.setOperatorId(userId);
            documentVersion.setOperator(username);
            versionMapper.insert(documentVersion);

            DocumentContentDoc contentDoc = new DocumentContentDoc();
            contentDoc.setDocumentId(document.getId());
            contentDoc.setVersion(version);
            contentDoc.setFormat("markdown");
            contentDoc.setSourceFormat(parserId);
            contentDoc.setRawText(markdown);
            contentDoc.setBlocks(parsed.blocks());
            contentDoc.setOutline(parsed.outline());
            contentDoc.setContentHash(contentHash);
            contentDoc.setParserVersion(parserVersion);
            contentDoc.setCreatedAt(LocalDateTime.now());
            contentDoc = contentRepository.save(contentDoc);

            documentVersion.setContentRef(contentDoc.getId());
            documentVersion.setIngestStatus(KnowledgeConstants.INGEST_CHUNKED);
            versionMapper.updateById(documentVersion);

            insertChunks(document, version, drafts, tags);

            // 指标自动发现：只生成 suggested 关联，不覆盖人工结果；失败不影响入库
            suggestMetricLinks(document.getId(), version);
            // 待建指标候选：从正文抽 XX率 / XX量 / XX均价 等
            suggestMetricCandidates(document.getId(), version);

            document.setCurrentVersion(version);
            // 暂存文档（异步 OCR 先建 draft）拿到正文后转为 active，与同步导入的最终状态一致
            if (KnowledgeConstants.STATUS_DRAFT.equals(document.getStatus())) {
                document.setStatus(KnowledgeConstants.STATUS_ACTIVE);
            }
            documentMapper.updateById(document);

            jobService.succeed(jobId, KnowledgeConstants.INGEST_CHUNKED,
                    System.currentTimeMillis() - start);
            ImportResultVO result = documentConverter.toImportResult(document, documentVersion);
            result.setUnchanged(false);
            DocumentSourceFields.fillResult(result, document);
            auditClient.record("DOCUMENT_IMPORT", "导入文档", "document",
                    document.getId(), document.getTitle());
            return result;
        } catch (RuntimeException e) {
            jobService.fail(jobId, "INGEST_FAILED", errorMessage(e),
                    System.currentTimeMillis() - start);
            throw e;
        }
    }

    @Override
    public String getTitle(Long id) {
        return requireDocument(id).getTitle();
    }

    @Override
    @Transactional
    public Long createStaging(DocumentStagingCommand command, Long userId, String username) {
        String title = command.title() == null ? "" : command.title().trim();
        if (title.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "title 不能为空");
        }
        if (title.length() > MAX_TITLE_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "title 不能超过 255 字符");
        }
        long documentId = IdWorker.getId();
        RqDocument document = new RqDocument();
        document.setId(documentId);
        document.setCode("DOC-" + documentId);
        document.setSourceType(normalizeSourceType(command.sourceType()));
        document.setSourceRef(DocumentSourceFields.trimToNull(command.sourceRef()));
        document.setSourceSpace(DocumentSourceFields.trimToNull(command.sourceSpace()));
        document.setSourceVersion(DocumentSourceFields.trimToNull(command.sourceVersion()));
        // draft + currentVersion=0：正文还没到，列表里可见但不可检索
        document.setStatus(KnowledgeConstants.STATUS_DRAFT);
        document.setOwnerId(userId);
        document.setOwnerName(username);
        document.setCurrentVersion(0);
        document.setTitle(title);
        document.setModuleId(command.moduleId());
        document.setDocType(normalizeEnum(command.docType(), KnowledgeConstants.DOC_TYPES,
                "other", "docType"));
        document.setSensitivity(normalizeEnum(command.sensitivity(),
                KnowledgeConstants.SENSITIVITIES, KnowledgeConstants.SENSITIVITY_INTERNAL,
                "sensitivity"));
        document.setTags(command.tags() == null ? List.of() : normalizeTags(command.tags()));
        documentMapper.insert(document);
        return documentId;
    }

    @Override
    @Transactional
    public void attachOcrMeta(Long documentId, Integer version, OcrVersionMeta meta) {
        if (documentId == null || version == null || meta == null) {
            return;
        }
        RqDocumentVersion row = findVersion(documentId, version);
        if (row == null) {
            log.warn("补写 OCR 元数据失败：版本不存在 documentId={}, version={}", documentId, version);
            return;
        }
        row.setPageCount(meta.pageCount());
        row.setOriginalRef(meta.originalRef());
        row.setOriginalSize(meta.originalSize());
        row.setOriginalSha256(meta.originalSha256());
        versionMapper.updateById(row);
    }

    @Override
    public java.util.Optional<OcrOriginalRef> findOriginal(Long documentId, Integer version) {
        if (documentId == null) {
            return java.util.Optional.empty();
        }
        RqDocument document = requireDocument(documentId);
        int target = version != null ? version : safeInt(document.getCurrentVersion());
        if (target <= 0) {
            return java.util.Optional.empty();
        }
        RqDocumentVersion row = findVersion(documentId, target);
        if (row == null || row.getOriginalRef() == null || row.getOriginalRef().isBlank()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new OcrOriginalRef(
                row.getOriginalRef(), row.getPageCount(), document.getSourceRef()));
    }

    @Override
    public SourceDocumentRef findSource(String sourceType, String sourceRef) {
        if (isBlank(sourceType) || isBlank(sourceRef)) {
            return null;
        }
        RqDocument document = documentMapper.selectOne(new LambdaQueryWrapper<RqDocument>()
                .eq(RqDocument::getSourceType, sourceType.trim().toLowerCase(Locale.ROOT))
                .eq(RqDocument::getSourceRef, sourceRef.trim())
                .orderByDesc(RqDocument::getUpdatedAt)
                .last("LIMIT 1"));
        return document == null ? null : DocumentSourceFields.toRef(document);
    }

    @Override
    public List<SourceDocumentRef> listSources(String sourceType, String sourceSpace) {
        if (isBlank(sourceType) || isBlank(sourceSpace)) {
            return List.of();
        }
        return documentMapper.selectList(new LambdaQueryWrapper<RqDocument>()
                        .eq(RqDocument::getSourceType, sourceType.trim().toLowerCase(Locale.ROOT))
                        .eq(RqDocument::getSourceSpace, sourceSpace.trim())
                        .orderByDesc(RqDocument::getUpdatedAt))
                .stream()
                .map(DocumentSourceFields::toRef)
                .toList();
    }

    @Override
    @Transactional
    public int archiveDocumentsExcept(String sourceType, String sourceSpace,
                                      Collection<Long> keepDocumentIds) {
        if (isBlank(sourceType) || isBlank(sourceSpace)) {
            return 0;
        }
        LambdaUpdateWrapper<RqDocument> wrapper = new LambdaUpdateWrapper<RqDocument>()
                .eq(RqDocument::getSourceType, sourceType.trim().toLowerCase(Locale.ROOT))
                .eq(RqDocument::getSourceSpace, sourceSpace.trim())
                .ne(RqDocument::getStatus, KnowledgeConstants.STATUS_ARCHIVED)
                .set(RqDocument::getStatus, KnowledgeConstants.STATUS_ARCHIVED);
        if (keepDocumentIds != null && !keepDocumentIds.isEmpty()) {
            wrapper.notIn(RqDocument::getId, keepDocumentIds);
        }
        return documentMapper.update(null, wrapper);
    }

    @Override
    public boolean reactivate(Long id) {
        if (id == null) {
            return false;
        }
        return documentMapper.update(null, new LambdaUpdateWrapper<RqDocument>()
                .eq(RqDocument::getId, id)
                .eq(RqDocument::getStatus, KnowledgeConstants.STATUS_ARCHIVED)
                .set(RqDocument::getStatus, KnowledgeConstants.STATUS_ACTIVE)) > 0;
    }

    @Override
    public DocumentDetailVO detail(Long id) {
        documentAclService.assertRead(id);
        RqDocument document = requireDocument(id);
        List<RqDocumentVersion> versions = versionMapper.selectList(
                new LambdaQueryWrapper<RqDocumentVersion>()
                        .eq(RqDocumentVersion::getDocumentId, id)
                        .orderByDesc(RqDocumentVersion::getVersion));
        RqDocumentVersion current = versions.stream()
                .filter(v -> v.getVersion().equals(document.getCurrentVersion()))
                .findFirst()
                .orElse(null);

        DocumentDetailVO vo = documentConverter.toDetailVO(document, current);
        vo.setVersions(versions.stream().map(documentConverter::toVersionVO).toList());

        List<RqChunk> chunks = current == null ? List.of() : chunkMapper.selectList(
                new LambdaQueryWrapper<RqChunk>()
                        .eq(RqChunk::getDocumentId, id)
                        .eq(RqChunk::getVersion, current.getVersion())
                        .orderByAsc(RqChunk::getChunkNo)
                        .last("LIMIT " + CHUNK_PREVIEW_LIMIT));
        vo.setChunks(chunks.stream().map(chunk -> documentConverter.toChunkVO(chunk, true)).toList());
        vo.setPageLinks(docLinkService.listPageLinksByDocument(id));
        vo.setMetricLinks(docLinkService.listMetricLinksByDocument(id));
        return vo;
    }

    @Override
    public DocumentContentVO content(Long id, Integer version) {
        RqDocument document = requireDocument(id);
        int target = version != null ? version : safeInt(document.getCurrentVersion());
        if (target <= 0) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "文档尚未成功入库，暂无原文");
        }
        DocumentContentDoc content = contentRepository.findByDocumentIdAndVersion(id, target)
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND,
                        "原文不存在: version=" + target));
        DocumentContentVO vo = new DocumentContentVO();
        vo.setDocumentId(id);
        vo.setVersion(target);
        vo.setTitle(document.getTitle());
        vo.setFormat(content.getFormat());
        vo.setSourceFormat(content.getSourceFormat());
        vo.setContent(content.getRawText());
        vo.setCharCount(content.getRawText() == null ? 0 : content.getRawText().length());
        vo.setOutline(content.getOutline());
        vo.setCreatedAt(content.getCreatedAt());
        return vo;
    }

    @Override
    public PageResult<ChunkVO> listChunks(DocumentChunkListDTO dto) {
        documentAclService.assertRead(dto.getDocumentId());
        RqDocument document = requireDocument(dto.getDocumentId());
        int version = dto.getVersion() != null
                ? dto.getVersion()
                : safeInt(document.getCurrentVersion());
        if (version <= 0) {
            return PageResult.of(List.of(), 0);
        }
        int pageNo = dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = dto.getPageSize() != null ? Math.min(Math.max(dto.getPageSize(), 1), 200) : 20;
        Page<RqChunk> result = chunkMapper.selectPage(new Page<>(pageNo, pageSize),
                new LambdaQueryWrapper<RqChunk>()
                        .eq(RqChunk::getDocumentId, dto.getDocumentId())
                        .eq(RqChunk::getVersion, version)
                        .orderByAsc(RqChunk::getChunkNo));
        return PageResult.of(
                result.getRecords().stream().map(chunk -> documentConverter.toChunkVO(chunk, false)).toList(),
                result.getTotal());
    }

    @Override
    public PageResult<DocumentVersionVO> listVersions(DocumentVersionListDTO dto) {
        documentAclService.assertRead(dto.getDocumentId());
        requireDocument(dto.getDocumentId());
        int pageNo = dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = dto.getPageSize() != null ? Math.min(Math.max(dto.getPageSize(), 1), 100) : 20;
        Page<RqDocumentVersion> result = versionMapper.selectPage(new Page<>(pageNo, pageSize),
                new LambdaQueryWrapper<RqDocumentVersion>()
                        .eq(RqDocumentVersion::getDocumentId, dto.getDocumentId())
                        .orderByDesc(RqDocumentVersion::getVersion));
        return PageResult.of(result.getRecords().stream().map(documentConverter::toVersionVO).toList(),
                result.getTotal());
    }

    @Override
    @Transactional
    public DocumentVO update(DocumentUpdateDTO dto) {
        documentAclService.assertEdit(dto.getId());
        RqDocument document = requireDocument(dto.getId());
        if (dto.getTitle() != null) {
            String title = dto.getTitle().trim();
            if (title.isEmpty()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "title 不能为空");
            }
            if (title.length() > MAX_TITLE_LENGTH) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "title 不能超过 255 字符");
            }
            document.setTitle(title);
        }
        if (dto.getModuleId() != null) {
            document.setModuleId(dto.getModuleId());
        }
        if (dto.getDocType() != null && !dto.getDocType().isBlank()) {
            document.setDocType(normalizeEnum(dto.getDocType(), KnowledgeConstants.DOC_TYPES,
                    null, "docType"));
        }
        if (dto.getTags() != null) {
            document.setTags(normalizeTags(dto.getTags()));
        }
        if (dto.getSensitivity() != null && !dto.getSensitivity().isBlank()) {
            document.setSensitivity(normalizeEnum(dto.getSensitivity(),
                    KnowledgeConstants.SENSITIVITIES, null, "sensitivity"));
        }
        if (dto.getStatus() != null && !dto.getStatus().isBlank()) {
            document.setStatus(normalizeEnum(dto.getStatus(), KnowledgeConstants.DOC_STATUSES,
                    null, "status"));
        }
        documentMapper.updateById(document);
        auditClient.record("DOCUMENT_UPDATE", "更新文档", "document",
                document.getId(), document.getTitle());
        return documentConverter.toVO(document, findVersion(document.getId(), document.getCurrentVersion()));
    }

    @Override
    @Transactional
    public void delete(Long id) {
        documentAclService.assertEdit(id);
        requireDocument(id);
        chunkMapper.delete(new LambdaQueryWrapper<RqChunk>()
                .eq(RqChunk::getDocumentId, id));
        versionMapper.delete(new LambdaQueryWrapper<RqDocumentVersion>()
                .eq(RqDocumentVersion::getDocumentId, id));
        documentMapper.deleteById(id);
        // 派生索引清理是 fail-open：Qdrant 不可用时旧 point 会被检索回表复核丢弃
        qdrantClient.deleteByDocumentId(id);
        // OCR 原件同理：删不掉只告警，不影响文档本身被删除
        originalFileStore.deleteByDocument(id, null);
        auditClient.record("DOCUMENT_DELETE", "删除文档", "document", id, null);
    }

    @Override
    @Transactional
    public ReindexResultVO reindex(DocumentReindexDTO dto, Long userId, String username) {
        RqDocument document = requireDocument(dto.getId());
        int versionNo = dto.getVersion() != null
                ? dto.getVersion()
                : safeInt(document.getCurrentVersion());
        if (versionNo <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "文档尚未入库，无法重建索引");
        }
        RqDocumentVersion documentVersion = findVersion(document.getId(), versionNo);
        if (documentVersion == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "文档版本不存在: " + versionNo);
        }
        DocumentContentDoc contentDoc = contentRepository
                .findByDocumentIdAndVersion(document.getId(), versionNo)
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND,
                        "文档原文不存在，无法重建索引"));
        String rawText = contentDoc.getRawText() == null ? "" : contentDoc.getRawText();
        MarkdownParser.ParseResult parsed = markdownParser.parse(rawText);
        List<MarkdownChunker.ChunkDraft> drafts = markdownChunker.chunk(document.getTitle(), parsed.blocks());
        if (drafts.isEmpty()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "文档内容为空，无法切块");
        }

        Long jobId = jobService.begin(KnowledgeConstants.JOB_REINDEX, document.getId(),
                userId, username, document.getModuleId(), null);
        long start = System.currentTimeMillis();
        try {
            chunkMapper.deleteByDocumentVersion(document.getId(), versionNo);
            qdrantClient.deleteByDocumentVersion(document.getId(), versionNo);
            insertChunks(document, versionNo, drafts,
                    document.getTags() == null ? List.of() : document.getTags());
            suggestMetricLinks(document.getId(), versionNo);
            suggestMetricCandidates(document.getId(), versionNo);

            documentVersion.setCharCount(rawText.length());
            documentVersion.setHeadingCount(parsed.headingCount());
            documentVersion.setChunkCount(drafts.size());
            // 保留原始解析器版本，避免 PDF/DOCX 文档重建后变成 md-v1
            documentVersion.setParserVersion(isBlank(contentDoc.getParserVersion())
                    ? MarkdownParser.PARSER_VERSION
                    : contentDoc.getParserVersion());
            documentVersion.setChunkerVersion(MarkdownChunker.CHUNKER_VERSION);
            documentVersion.setIngestStatus(KnowledgeConstants.INGEST_CHUNKED);
            documentVersion.setErrorMessage(null);
            versionMapper.updateById(documentVersion);

            jobService.succeed(jobId, KnowledgeConstants.INGEST_CHUNKED,
                    System.currentTimeMillis() - start);

            ReindexResultVO vo = new ReindexResultVO();
            vo.setDocumentId(document.getId());
            vo.setVersion(versionNo);
            vo.setCharCount(rawText.length());
            vo.setHeadingCount(parsed.headingCount());
            vo.setChunkCount(drafts.size());
            vo.setIngestStatus(KnowledgeConstants.INGEST_CHUNKED);
            return vo;
        } catch (RuntimeException e) {
            jobService.fail(jobId, "REINDEX_FAILED", errorMessage(e),
                    System.currentTimeMillis() - start);
            throw e;
        }
    }

    private void insertChunks(RqDocument document, int version,
                              List<MarkdownChunker.ChunkDraft> drafts, List<String> tags) {
        for (MarkdownChunker.ChunkDraft draft : drafts) {
            RqChunk chunk = new RqChunk();
            chunk.setDocumentId(document.getId());
            chunk.setVersion(version);
            chunk.setChunkNo(draft.chunkNo());
            chunk.setChunkType(draft.chunkType());
            chunk.setHeadingPath(truncate(draft.headingPath(), 500));
            chunk.setPageStart(draft.pageStart());
            chunk.setPageEnd(draft.pageEnd());
            chunk.setText(draft.text());
            chunk.setTextLen(draft.text().length());
            chunk.setModuleId(document.getModuleId());
            chunk.setTags(tags);
            chunk.setSensitivity(document.getSensitivity());
            chunk.setContentHash(HashUtils.sha256(draft.text()));
            chunk.setEmbeddingStatus(KnowledgeConstants.EMBEDDING_NONE);
            chunk.setMetricCodes(chunkTypeClassifier.extractMetricCodes(draft.text()));
            chunkMapper.insert(chunk);
        }
    }

    /** 指标自动发现是增强能力：任何异常都只告警，不影响文档入库 */
    private void suggestMetricLinks(Long documentId, int version) {
        try {
            metricLinkSuggester.suggest(documentId, version);
        } catch (RuntimeException e) {
            log.warn("指标自动发现失败，跳过: documentId={}, version={}, error={}",
                    documentId, version, e.getMessage());
        }
    }

    /** 待建指标候选同样是增强能力：失败不影响入库 */
    private void suggestMetricCandidates(Long documentId, int version) {
        try {
            metricSuggestionService.suggest(documentId, version);
        } catch (RuntimeException e) {
            log.warn("待建指标候选抽取失败，跳过: documentId={}, version={}, error={}",
                    documentId, version, e.getMessage());
        }
    }

    private void validateCommand(DocumentImportCommand command) {
        if (command == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "导入参数不能为空");
        }
        String title = command.title() == null ? "" : command.title().trim();
        if (title.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "title 不能为空");
        }
        if (title.length() > MAX_TITLE_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "title 不能超过 255 字符");
        }
        String markdown = command.markdown();
        if (markdown == null || markdown.isBlank()) {
            String field = KnowledgeConstants.SOURCE_MANUAL.equals(command.sourceType())
                    ? "contentMd" : "文档内容";
            throw new BusinessException(ResultCode.PARAM_ERROR, field + " 不能为空");
        }
        if (markdown.length() > properties.getIngest().getMaxContentChars()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "文档内容超过上限 " + properties.getIngest().getMaxContentChars() + " 字符");
        }
    }

    private String normalizeSourceType(String value) {
        if (isBlank(value)) {
            return KnowledgeConstants.SOURCE_MANUAL;
        }
        return normalizeEnum(value, KnowledgeConstants.SOURCE_TYPES, null, "sourceType");
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private RqDocument requireDocument(Long id) {
        if (id == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "id 不能为空");
        }
        RqDocument document = documentMapper.selectById(id);
        if (document == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "文档不存在: " + id);
        }
        return document;
    }

    private RqDocumentVersion findVersion(Long documentId, Integer version) {
        if (documentId == null || version == null || version <= 0) {
            return null;
        }
        return versionMapper.selectOne(new LambdaQueryWrapper<RqDocumentVersion>()
                .eq(RqDocumentVersion::getDocumentId, documentId)
                .eq(RqDocumentVersion::getVersion, version));
    }

    private RqDocumentVersion findVersionByHash(Long documentId, String contentHash) {
        return versionMapper.selectOne(new LambdaQueryWrapper<RqDocumentVersion>()
                .eq(RqDocumentVersion::getDocumentId, documentId)
                .eq(RqDocumentVersion::getContentHash, contentHash));
    }

    private Map<Long, RqDocumentVersion> loadCurrentVersions(List<RqDocument> documents) {
        if (documents.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = documents.stream().map(RqDocument::getId).toList();
        List<RqDocumentVersion> versions = versionMapper.selectList(
                new LambdaQueryWrapper<RqDocumentVersion>()
                        .in(RqDocumentVersion::getDocumentId, ids));
        Map<Long, RqDocumentVersion> result = new HashMap<>();
        for (RqDocument document : documents) {
            Integer current = document.getCurrentVersion();
            versions.stream()
                    .filter(v -> v.getDocumentId().equals(document.getId())
                            && v.getVersion().equals(current))
                    .findFirst()
                    .ifPresent(v -> result.put(document.getId(), v));
        }
        return result;
    }

    private String normalizeEnum(String value, Set<String> allowed, String defaultValue, String field) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    field + " 不支持: " + value + "，可选值 " + allowed);
        }
        return normalized;
    }

    private String normalizeOptionalEnum(String value, Set<String> allowed, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return normalizeEnum(value, allowed, null, field);
    }

    private List<String> normalizeTags(List<String> tags) {
        if (tags == null) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : tags) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String tag = raw.trim();
            if (tag.length() > MAX_TAG_LENGTH) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "单个标签不能超过 " + MAX_TAG_LENGTH + " 字符");
            }
            result.add(tag);
        }
        if (result.size() > MAX_TAGS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "标签数量不能超过 " + MAX_TAGS + " 个");
        }
        return new ArrayList<>(result);
    }

    private int safeInt(Integer value) {
        return value == null ? 0 : value;
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private String errorMessage(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
