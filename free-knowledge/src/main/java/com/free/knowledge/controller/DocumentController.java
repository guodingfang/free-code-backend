package com.free.knowledge.controller;

import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.exception.BusinessException;
import com.free.common.security.RequirePerm;
import com.free.common.security.UserContext;
import com.free.knowledge.model.dto.ConfluenceImportDTO;
import com.free.knowledge.model.dto.ConfluenceSyncDTO;
import com.free.knowledge.model.dto.DocumentChunkListDTO;
import com.free.knowledge.model.dto.DocumentImportDTO;
import com.free.knowledge.model.dto.DocumentListDTO;
import com.free.knowledge.model.dto.DocumentReindexDTO;
import com.free.knowledge.model.dto.DocumentUpdateDTO;
import com.free.knowledge.model.dto.DocumentUploadDTO;
import com.free.knowledge.model.dto.DocumentVersionListDTO;
import com.free.knowledge.model.dto.YuqueImportDTO;
import com.free.knowledge.model.dto.YuqueSyncDTO;
import com.free.knowledge.model.vo.ChunkVO;
import com.free.knowledge.model.vo.ConfluenceStatusVO;
import com.free.knowledge.model.vo.ConfluenceSyncResultVO;
import com.free.knowledge.model.vo.DocumentContentVO;
import com.free.knowledge.model.vo.DocumentDetailVO;
import com.free.knowledge.model.vo.DocumentVO;
import com.free.knowledge.model.vo.DocumentVersionVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.OcrStatusVO;
import com.free.knowledge.model.vo.ReindexResultVO;
import com.free.knowledge.model.vo.YuqueStatusVO;
import com.free.knowledge.model.vo.YuqueSyncResultVO;
import com.free.knowledge.service.ConfluenceSyncService;
import com.free.knowledge.service.DocumentAclService;
import com.free.knowledge.service.DocumentService;
import com.free.knowledge.service.DocumentSourceService;
import com.free.knowledge.service.OcrService;
import com.free.knowledge.service.OriginalFileStore;
import com.free.knowledge.service.YuqueSyncService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "知识文档", description = "需求 / 设计文档的导入、切块与元数据管理")
@RestController
@RequestMapping("/api/knowledge/documents")
@RequiredArgsConstructor
public class DocumentController {

    private final DocumentService documentService;
    private final DocumentSourceService documentSourceService;
    private final ConfluenceSyncService confluenceSyncService;
    private final OcrService ocrService;
    private final YuqueSyncService yuqueSyncService;
    private final DocumentAclService documentAclService;
    private final OriginalFileStore originalFileStore;

    @Operation(summary = "文档列表",
            description = "分页查询文档。keyword 匹配标题；docType / moduleId / status / sensitivity 精确筛选")
    @PostMapping("/list")
    public R<PageResult<DocumentVO>> list(@RequestBody DocumentListDTO dto) {
        return R.ok(documentService.list(dto));
    }

    @Operation(summary = "上传文档文件",
            description = "multipart 上传 .md/.markdown/.txt/.pdf/.docx，解析为 Markdown 后走统一入库；"
                    + "documentId 为空表示新建文档")
    @RequirePerm("knowledge:doc:upload")
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<ImportResultVO> upload(@RequestParam("file") MultipartFile file,
                                    @ModelAttribute DocumentUploadDTO dto) {
        return R.ok(documentSourceService.upload(file, dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "导入 Markdown 文档",
            description = "解析、切块并落库。documentId 为空表示新建文档；相同内容重复导入返回已有版本")
    @RequirePerm("knowledge:doc:upload")
    @PostMapping("/import")
    public R<ImportResultVO> importDocument(@Valid @RequestBody DocumentImportDTO dto) {
        return R.ok(documentService.importDocument(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "Confluence 单页导入",
            description = "pageUrl 或 pageId 二选一；按 source_ref=pageId 更新已有文档")
    @PostMapping("/confluence/import")
    public R<ImportResultVO> importConfluencePage(@RequestBody ConfluenceImportDTO dto) {
        return R.ok(documentSourceService.importConfluencePage(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "Confluence 空间同步",
            description = "按 spaceKey 分页拉取页面；limit 默认 50，上限由 max-pages-per-sync 控制")
    @PostMapping("/confluence/sync")
    public R<ConfluenceSyncResultVO> syncConfluence(@RequestBody ConfluenceSyncDTO dto) {
        return R.ok(confluenceSyncService.sync(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "Confluence 可用性",
            description = "只读探测：是否启用、配置是否齐备、允许的 host；不发起上游请求，不返回 token")
    @GetMapping("/confluence/status")
    public R<ConfluenceStatusVO> confluenceStatus() {
        return R.ok(documentSourceService.confluenceStatus());
    }

    @Operation(summary = "OCR 可用性",
            description = "只读探测：是否启用、base-url 是否配置、free-ocr 是否就绪、页数与像素上限；"
                    + "不发起识别，不返回任何凭据。前端据此决定是否放开图片 / 扫描件入口")
    @GetMapping("/ocr/status")
    public R<OcrStatusVO> ocrStatus() {
        return R.ok(ocrService.status());
    }

    @Operation(summary = "语雀单篇导入",
            description = "slug 或 docId 二选一；按 source_ref=docId 更新已有文档；"
                    + "正文会先剥离语雀内联 HTML 再入库")
    @RequirePerm("knowledge:doc:upload")
    @PostMapping("/yuque/import")
    public R<ImportResultVO> importYuqueDoc(@RequestBody YuqueImportDTO dto) {
        return R.ok(yuqueSyncService.importOne(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "语雀子树同步",
            description = "按 tocRootUuid 限定目录子树分页拉取文档；limit 默认 50，"
                    + "上限由 knowledge.yuque.max-docs-per-sync 控制")
    @RequirePerm("knowledge:doc:upload")
    @PostMapping("/yuque/sync")
    public R<YuqueSyncResultVO> syncYuque(@RequestBody YuqueSyncDTO dto) {
        return R.ok(yuqueSyncService.sync(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "语雀可用性",
            description = "只读探测：是否启用、配置是否齐备、允许的 host；不发起上游请求，不返回 Cookie")
    @GetMapping("/yuque/status")
    public R<YuqueStatusVO> yuqueStatus() {
        return R.ok(yuqueSyncService.status());
    }

    @Operation(summary = "文档详情",
            description = "返回文档元数据、currentVersion 当前版本对象、全部版本、关联与切块预览（最多 200 条）；id 走 query")
    @GetMapping("/detail")
    public R<DocumentDetailVO> detail(@RequestParam Long id) {
        return R.ok(documentService.detail(id));
    }

    @Operation(summary = "文档原文",
            description = "返回指定版本的规范 Markdown；version 缺省当前版本。"
                    + "上传文件不保留原始二进制，返回的是解析后的原文")
    @GetMapping("/content")
    public R<DocumentContentVO> content(@RequestParam Long id,
                                        @RequestParam(required = false) Integer version) {
        return R.ok(documentService.content(id, version));
    }

    @Operation(summary = "扫描件原件 / 原页图",
            description = "OCR 文档可回看原件：不传 page 返回原件字节（PDF 或图片），"
                    + "传 page 返回该页 JPEG（1 起）。非 OCR 文档返回 1100。"
                    + "这是二进制接口，不走统一 R 信封")
    @GetMapping("/original")
    public ResponseEntity<byte[]> original(@RequestParam Long id,
                                           @RequestParam(required = false) Integer version,
                                           @RequestParam(required = false) Integer page) {
        documentAclService.assertRead(id);
        DocumentService.OcrOriginalRef original = documentService.findOriginal(id, version)
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND,
                        "该文档没有保存原件（仅扫描件 / 图片会保存），或版本不存在"));
        byte[] content = originalFileStore.load(original.ref())
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND,
                        "原件不存在或已被清理"));
        // 图片文档只有 1 页，原图本身就是"第 1 页"，不应该走 PDF 渲染
        if (page == null || isImageOriginal(original.fileName(), content)) {
            if (page != null && page != 1) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "图片文档只有 1 页，page 只能是 1");
            }
            MediaType mediaType = detectImageMediaType(content);
            return ResponseEntity.ok()
                    .contentType(mediaType)
                    .header("Content-Disposition",
                            "inline; filename=\"original-" + id + "\"")
                    .body(content);
        }
        byte[] image = ocrService.renderPage(content, page);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .header("Content-Disposition",
                        "inline; filename=\"page-" + page + ".jpg\"")
                .body(image);
    }

    /** 原件本身就是图片（扫描件 PDF 才需要渲染成页图） */
    private boolean isImageOriginal(String fileName, byte[] content) {
        if (fileName != null) {
            String lower = fileName.toLowerCase(java.util.Locale.ROOT);
            if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                    || lower.endsWith(".bmp") || lower.endsWith(".tif") || lower.endsWith(".tiff")) {
                return true;
            }
        }
        // 文件名不可靠时按魔数兜底（PDF 一定以 %PDF- 开头）
        return content.length >= 4
                && !(content[0] == '%' && content[1] == 'P' && content[2] == 'D' && content[3] == 'F');
    }

    private MediaType detectImageMediaType(byte[] content) {
        if (content.length >= 3 && (content[0] & 0xFF) == 0xFF
                && (content[1] & 0xFF) == 0xD8 && (content[2] & 0xFF) == 0xFF) {
            return MediaType.IMAGE_JPEG;
        }
        return MediaType.IMAGE_PNG;
    }

    @Operation(summary = "切块分页",
            description = "按版本分页查询切块，version 缺省为当前版本；返回完整正文（不截断）")
    @PostMapping("/chunks")
    public R<PageResult<ChunkVO>> chunks(@Valid @RequestBody DocumentChunkListDTO dto) {
        return R.ok(documentService.listChunks(dto));
    }

    @Operation(summary = "版本分页", description = "按版本号倒序分页查询文档版本")
    @PostMapping("/versions")
    public R<PageResult<DocumentVersionVO>> versions(@Valid @RequestBody DocumentVersionListDTO dto) {
        return R.ok(documentService.listVersions(dto));
    }

    @Operation(summary = "更新文档元数据", description = "只更新标题 / 归属 / 类型 / 标签 / 密级 / 状态，不更新正文")
    @RequirePerm("knowledge:doc:update")
    @PostMapping("/update")
    public R<DocumentVO> update(@Valid @RequestBody DocumentUpdateDTO dto) {
        return R.ok(documentService.update(dto));
    }

    @Operation(summary = "删除文档", description = "软删除文档、版本与切块")
    @RequirePerm("knowledge:doc:delete")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        documentService.delete(dto.getId());
        return R.ok(null);
    }

    @Operation(summary = "重建索引",
            description = "按指定版本（缺省当前版本）重新解析 Mongo 原文并重建切块；不产生新版本")
    @RequirePerm("knowledge:doc:update")
    @PostMapping("/reindex")
    public R<ReindexResultVO> reindex(@Valid @RequestBody DocumentReindexDTO dto) {
        return R.ok(documentService.reindex(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }
}
