package com.free.knowledge.controller;

import com.free.common.core.PageResult;
import com.free.common.core.R;
import com.free.common.dto.IdDTO;
import com.free.common.security.UserContext;
import com.free.knowledge.model.dto.DocumentChunkListDTO;
import com.free.knowledge.model.dto.DocumentImportDTO;
import com.free.knowledge.model.dto.DocumentListDTO;
import com.free.knowledge.model.dto.DocumentReindexDTO;
import com.free.knowledge.model.dto.DocumentUpdateDTO;
import com.free.knowledge.model.dto.DocumentVersionListDTO;
import com.free.knowledge.model.vo.ChunkVO;
import com.free.knowledge.model.vo.DocumentDetailVO;
import com.free.knowledge.model.vo.DocumentVO;
import com.free.knowledge.model.vo.DocumentVersionVO;
import com.free.knowledge.model.vo.ImportResultVO;
import com.free.knowledge.model.vo.ReindexResultVO;
import com.free.knowledge.service.DocumentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "知识文档", description = "需求 / 设计文档的导入、切块与元数据管理")
@RestController
@RequestMapping("/api/knowledge/documents")
@RequiredArgsConstructor
public class DocumentController {

    private final DocumentService documentService;

    @Operation(summary = "文档列表",
            description = "分页查询文档。keyword 匹配标题；docType / moduleId / status / sensitivity 精确筛选")
    @PostMapping("/list")
    public R<PageResult<DocumentVO>> list(@RequestBody DocumentListDTO dto) {
        return R.ok(documentService.list(dto));
    }

    @Operation(summary = "导入 Markdown 文档",
            description = "解析、切块并落库。documentId 为空表示新建文档；相同内容重复导入返回已有版本")
    @PostMapping("/import")
    public R<ImportResultVO> importDocument(@Valid @RequestBody DocumentImportDTO dto) {
        return R.ok(documentService.importDocument(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }

    @Operation(summary = "文档详情",
            description = "返回文档元数据、currentVersion 当前版本对象、全部版本、关联与切块预览（最多 200 条）；id 走 query")
    @GetMapping("/detail")
    public R<DocumentDetailVO> detail(@RequestParam Long id) {
        return R.ok(documentService.detail(id));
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
    @PostMapping("/update")
    public R<DocumentVO> update(@Valid @RequestBody DocumentUpdateDTO dto) {
        return R.ok(documentService.update(dto));
    }

    @Operation(summary = "删除文档", description = "软删除文档、版本与切块")
    @PostMapping("/delete")
    public R<Void> delete(@Valid @RequestBody IdDTO dto) {
        documentService.delete(dto.getId());
        return R.ok(null);
    }

    @Operation(summary = "重建索引",
            description = "按指定版本（缺省当前版本）重新解析 Mongo 原文并重建切块；不产生新版本")
    @PostMapping("/reindex")
    public R<ReindexResultVO> reindex(@Valid @RequestBody DocumentReindexDTO dto) {
        return R.ok(documentService.reindex(dto, UserContext.getUserId(),
                UserContext.getUsername()));
    }
}
